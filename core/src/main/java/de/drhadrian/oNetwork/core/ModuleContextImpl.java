package de.drhadrian.oNetwork.core;

import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.tree.LiteralCommandNode;
import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.event.EventHandler;
import com.velocitypowered.api.proxy.ProxyServer;
import de.drhadrian.oNetwork.api.config.ModuleConfig;
import de.drhadrian.oNetwork.api.module.ModuleContext;
import de.drhadrian.oNetwork.api.module.ModuleInfo;
import de.drhadrian.oNetwork.api.module.TaskHandle;
import de.drhadrian.oNetwork.api.server.Reachability;
import de.drhadrian.oNetwork.api.server.ServerStatus;
import de.drhadrian.oNetwork.api.service.Services;
import de.drhadrian.oNetwork.api.storage.StorageService;
import de.drhadrian.oNetwork.api.text.Texts;
import com.velocitypowered.api.proxy.Player;
import de.drhadrian.oNetwork.api.network.GroupInfo;
import de.drhadrian.oNetwork.api.network.GroupSnapshot;
import de.drhadrian.oNetwork.api.network.KickEvent;
import de.drhadrian.oNetwork.api.network.MotdProvider;
import de.drhadrian.oNetwork.api.network.Network;
import de.drhadrian.oNetwork.api.network.ServerSnapshot;
import de.drhadrian.oNetwork.api.network.StateChange;
import de.drhadrian.oNetwork.api.network.StateSource;
import de.drhadrian.oNetwork.api.transfer.GateDecision;
import de.drhadrian.oNetwork.api.transfer.TransferCause;
import de.drhadrian.oNetwork.api.transfer.TransferEvent;
import de.drhadrian.oNetwork.api.transfer.TransferGate;
import de.drhadrian.oNetwork.api.transfer.TransferHandle;
import de.drhadrian.oNetwork.api.transfer.TransferRequest;
import de.drhadrian.oNetwork.api.transfer.TransferService;
import de.drhadrian.oNetwork.network.NetworkImpl;
import de.drhadrian.oNetwork.transfer.TransferServiceImpl;
import java.util.UUID;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * A module's context for one enable: everything registered through it is remembered and undone by
 * {@link #close()}, in reverse order, each step on its own so one failure can't skip the others.
 * After {@code close()} every registration attempt throws (a module can't leak work past its disable).
 */
public final class ModuleContextImpl implements ModuleContext {

    /** What a context needs from the core; shared by all modules. */
    public record Shared(ProxyServer proxy, ProxyBridge bridge, CommandTree commands, ServiceRegistry services,
                         ServerStatusTracker servers, Texts texts, String environment, NetworkImpl network, TransferServiceImpl transfers) {
    }

    private final ModuleInfo info;
    private final Shared shared;
    private final Logger logger;
    private final ModuleConfig config;
    private final Path dataDirectory;
    private final List<Runnable> undo = new ArrayList<>();
    private final AtomicBoolean closed = new AtomicBoolean();
    private final Services scopedServices;
    private final ServerStatus scopedServers;
    private final Network scopedNetwork;
    private final TransferService scopedTransfers;

    public ModuleContextImpl(final ModuleInfo info, final Shared shared, final Logger logger, final ModuleConfig config, final Path dataDirectory) {
        this.info = info;
        this.shared = shared;
        this.logger = logger;
        this.config = config;
        this.dataDirectory = dataDirectory;
        this.scopedServices = new Services() {
            @Override
            public <T> void provide(final Class<T> type, final T service) {
                ModuleContextImpl.this.track(() -> ModuleContextImpl.this.shared.services().removeAll(info.id()));
                ModuleContextImpl.this.shared.services().provide(info.id(), type, service);
            }

            @Override
            public <T> Optional<T> get(final Class<T> type) {
                return ModuleContextImpl.this.shared.services().get(type);
            }
        };
        this.scopedServers = new ServerStatus() {
            @Override
            public void watch(final Collection<String> servers) {
                ModuleContextImpl.this.track(() -> ModuleContextImpl.this.shared.servers().unwatch(info.id()));
                ModuleContextImpl.this.shared.servers().watch(info.id(), servers);
            }

            @Override
            public Reachability of(final String server) {
                return ModuleContextImpl.this.shared.servers().of(server);
            }

            @Override
            public boolean registered(final String server) {
                return ModuleContextImpl.this.shared.servers().registered(server);
            }
        };
        this.scopedNetwork = new ScopedNetwork();
        this.scopedTransfers = new ScopedTransfers();
    }

    /** The core's {@link Network}; what a module registers is removed when it stops. */
    private final class ScopedNetwork implements Network {
        private NetworkImpl network() {
            return ModuleContextImpl.this.shared.network();
        }

        @Override
        public List<GroupInfo> groups() {
            return this.network().groups();
        }

        @Override
        public Optional<GroupInfo> group(final String name) {
            return this.network().group(name);
        }

        @Override
        public Optional<GroupInfo> groupOf(final String server) {
            return this.network().groupOf(server);
        }

        @Override
        public List<String> resolve(final String serverOrGroup) {
            return this.network().resolve(serverOrGroup);
        }

        @Override
        public String displayName(final String serverOrGroup) {
            return this.network().displayName(serverOrGroup);
        }

        @Override
        public boolean accepts(final String server, final int protocol) {
            return this.network().accepts(server, protocol);
        }

        @Override
        public String versionsText(final String server) {
            return this.network().versionsText(server);
        }

        @Override
        public ServerSnapshot state(final String server) {
            return this.network().state(server);
        }

        @Override
        public GroupSnapshot groupState(final String group) {
            return this.network().groupState(group);
        }

        @Override
        public List<ServerSnapshot> states() {
            return this.network().states();
        }

        @Override
        public void onStateChange(final Consumer<StateChange> listener) {
            synchronized (ModuleContextImpl.this.undo) {
                ModuleContextImpl.this.ensureOpen();
                ModuleContextImpl.this.undo.add(this.network().listenStates(listener));
            }
        }

        @Override
        public void onKick(final Consumer<KickEvent> listener) {
            synchronized (ModuleContextImpl.this.undo) {
                ModuleContextImpl.this.ensureOpen();
                ModuleContextImpl.this.undo.add(this.network().listenKicks(listener));
            }
        }

        @Override
        public void reportKick(final KickEvent kick) {
            this.network().reportKick(kick);
        }

        @Override
        public StateSource registerStateSource(final String name, final int priority) {
            synchronized (ModuleContextImpl.this.undo) {
                ModuleContextImpl.this.ensureOpen();
                final NetworkImpl.Registered registered = this.network().addStateSource(name, priority);
                ModuleContextImpl.this.undo.add(registered.remove());
                return registered.source();
            }
        }

        @Override
        public void addMotdProvider(final MotdProvider provider) {
            synchronized (ModuleContextImpl.this.undo) {
                ModuleContextImpl.this.ensureOpen();
                ModuleContextImpl.this.undo.add(this.network().addMotd(provider));
            }
        }
    }

    /** The core's {@link TransferService}; a module's transfers, gates and listeners end when it stops. */
    private final class ScopedTransfers implements TransferService {
        private TransferServiceImpl transfers() {
            return ModuleContextImpl.this.shared.transfers();
        }

        @Override
        public TransferHandle move(final TransferRequest request) {
            synchronized (ModuleContextImpl.this.undo) {
                ModuleContextImpl.this.ensureOpen();
                final TransferHandle handle = this.transfers().move(request);
                ModuleContextImpl.this.undo.add(handle::cancel);
                return handle;
            }
        }

        @Override
        public Optional<TransferHandle> handle(final int id) {
            return this.transfers().handle(id);
        }

        @Override
        public List<TransferHandle> active() {
            return this.transfers().active();
        }

        @Override
        public void addGate(final TransferGate gate) {
            synchronized (ModuleContextImpl.this.undo) {
                ModuleContextImpl.this.ensureOpen();
                ModuleContextImpl.this.undo.add(this.transfers().gate(gate));
            }
        }

        @Override
        public GateDecision check(final Player player, final String server, final TransferCause cause) {
            return this.transfers().check(player, server, cause);
        }

        @Override
        public boolean withdraw(final UUID player) {
            return this.transfers().withdraw(player);
        }

        @Override
        public int playersPerSecond() {
            return this.transfers().playersPerSecond();
        }

        @Override
        public void onTransfer(final Consumer<TransferEvent> listener) {
            synchronized (ModuleContextImpl.this.undo) {
                ModuleContextImpl.this.ensureOpen();
                ModuleContextImpl.this.undo.add(this.transfers().listen(listener));
            }
        }
    }

    private void track(final Runnable action) {
        synchronized (this.undo) {
            this.ensureOpen();
            this.undo.add(action);
        }
    }

    private void ensureOpen() {
        if (this.closed.get()) {
            throw new IllegalStateException("module " + this.info.id() + " is not enabled any more");
        }
    }

    @Override
    public ModuleInfo info() {
        return this.info;
    }

    @Override
    public ProxyServer proxy() {
        return this.shared.proxy();
    }

    @Override
    public Logger logger() {
        return this.logger;
    }

    @Override
    public ModuleConfig config() {
        return this.config;
    }

    @Override
    public Path dataDirectory() {
        return this.dataDirectory;
    }

    @Override
    public <E> void listen(final Class<E> event, final short priority, final EventHandler<E> handler) {
        // A failing handler is logged and leaves the event as it was: Velocity's own behaviour applies.
        final EventHandler<E> guarded = e -> {
            try {
                handler.execute(e);
            } catch (final RuntimeException | LinkageError error) {
                this.logger.error("Error while handling {}; the event keeps Velocity's own result", event.getSimpleName(), error);
            }
        };
        synchronized (this.undo) {
            this.ensureOpen();
            this.undo.add(this.shared.bridge().listen(event, priority, guarded));
        }
    }

    @Override
    public TaskHandle runLater(final Duration delay, final Runnable task) {
        return this.schedule(delay, null, task);
    }

    @Override
    public TaskHandle repeat(final Duration delay, final Duration period, final Runnable task) {
        return this.schedule(delay, period, task);
    }

    private TaskHandle schedule(final Duration delay, final @Nullable Duration period, final Runnable task) {
        final AtomicBoolean stopped = new AtomicBoolean();
        final Runnable guarded = () -> {
            if (stopped.get()) {
                return;
            }
            try {
                task.run();
            } catch (final RuntimeException | LinkageError error) {
                this.logger.error("Error in a scheduled task", error);
            }
        };
        synchronized (this.undo) {
            this.ensureOpen();
            final TaskHandle scheduled = this.shared.bridge().schedule(delay, period, guarded);
            final TaskHandle handle = () -> {
                stopped.set(true);
                scheduled.cancel();
            };
            this.undo.add(handle::cancel);
            return handle;
        }
    }

    @Override
    public void command(final LiteralArgumentBuilder<CommandSource> subtree) {
        if (!subtree.getLiteral().equals(this.info.id())) {
            throw new IllegalArgumentException("module " + this.info.id() + " must register its commands under the literal \""
                + this.info.id() + "\", not \"" + subtree.getLiteral() + "\"");
        }
        final LiteralCommandNode<CommandSource> node = subtree.build();
        this.track(() -> this.shared.commands().remove(this.info.id()));
        this.shared.commands().add(this.info.id(), node);
    }

    @Override
    public Services services() {
        return this.scopedServices;
    }

    @Override
    public ServerStatus servers() {
        return this.scopedServers;
    }

    @Override
    public Network network() {
        return this.scopedNetwork;
    }

    @Override
    public TransferService transfers() {
        return this.scopedTransfers;
    }

    @Override
    public Texts texts() {
        return this.shared.texts();
    }

    @Override
    public Optional<StorageService> storage() {
        return Optional.empty();
    }

    @Override
    public String environment() {
        return this.shared.environment();
    }

    /** How many registrations are still active (tests and status). */
    public int registrations() {
        synchronized (this.undo) {
            return this.undo.size();
        }
    }

    public boolean closed() {
        return this.closed.get();
    }

    /**
     * Undoes everything registered through this context, newest first; each step on its own.
     *
     * @return how many steps failed (each is logged)
     */
    public int close() {
        final List<Runnable> steps;
        synchronized (this.undo) {
            if (!this.closed.compareAndSet(false, true)) {
                return 0;
            }
            steps = new ArrayList<>(this.undo);
            this.undo.clear();
        }
        int failed = 0;
        for (int i = steps.size() - 1; i >= 0; i--) {
            try {
                steps.get(i).run();
            } catch (final RuntimeException | LinkageError error) {
                failed++;
                this.logger.error("Removing a registration failed", error);
            }
        }
        return failed;
    }
}
