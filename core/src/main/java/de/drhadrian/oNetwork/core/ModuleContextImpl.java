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
                         ServerStatusTracker servers, Texts texts, String environment) {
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
