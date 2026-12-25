package de.drhadrian.oNetwork.network;

import de.drhadrian.oNetwork.api.network.GroupInfo;
import de.drhadrian.oNetwork.api.network.GroupSnapshot;
import de.drhadrian.oNetwork.api.network.KickEvent;
import de.drhadrian.oNetwork.api.network.MotdProvider;
import de.drhadrian.oNetwork.api.network.Network;
import de.drhadrian.oNetwork.api.network.PlayerCause;
import de.drhadrian.oNetwork.api.network.ServerSnapshot;
import de.drhadrian.oNetwork.api.network.ServerState;
import de.drhadrian.oNetwork.api.network.StateChange;
import de.drhadrian.oNetwork.api.network.StateSource;
import de.drhadrian.oNetwork.state.ServerStates;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * The core's {@link Network}: the groups of the current config, the server states, kick events, state
 * sources and MOTD providers. The {@code add…}/{@code listen…} methods return an undo action, which the
 * module contexts call when a module stops. Thread-safe.
 */
public final class NetworkImpl implements Network {

    private record GroupOverride(String source, ServerState state, @Nullable String note, int priority) {
    }

    private record Prioritized(String name, int priority) {
    }

    private volatile Groups groups = Groups.empty();
    private final ServerStates states;
    private final Predicate<String> registered;
    private final Logger logger;
    private final List<Consumer<KickEvent>> kickListeners = new CopyOnWriteArrayList<>();
    private final List<MotdProvider> motd = new CopyOnWriteArrayList<>();
    private final Map<String, Prioritized> sources = new ConcurrentHashMap<>();
    /** group → source → override. */
    private final Map<String, Map<String, GroupOverride>> groupOverrides = new ConcurrentHashMap<>();

    public NetworkImpl(final ServerStates states, final Predicate<String> registered, final Logger logger) {
        this.states = states;
        this.registered = registered;
        this.logger = logger;
    }

    public void groups(final Groups fresh) {
        this.groups = fresh;
    }

    public Groups currentGroups() {
        return this.groups;
    }

    public ServerStates stateStore() {
        return this.states;
    }

    @Override
    public List<GroupInfo> groups() {
        return this.groups.all();
    }

    @Override
    public Optional<GroupInfo> group(final String name) {
        return this.groups.group(name);
    }

    @Override
    public Optional<GroupInfo> groupOf(final String server) {
        return this.groups.groupOf(server);
    }

    @Override
    public List<String> resolve(final String serverOrGroup) {
        final Optional<GroupInfo> group = this.groups.group(serverOrGroup);
        if (group.isPresent()) {
            return group.get().servers();
        }
        return this.registered.test(serverOrGroup) ? List.of(serverOrGroup) : List.of();
    }

    @Override
    public String displayName(final String serverOrGroup) {
        return this.groups.group(serverOrGroup).or(() -> this.groups.groupOf(serverOrGroup))
            .map(GroupInfo::displayName).orElse(serverOrGroup);
    }

    @Override
    public boolean accepts(final String server, final int protocol) {
        final Optional<GroupInfo> group = this.groups.groupOf(server);
        return group.isEmpty() || group.get().versions().accepts(protocol, this.states.snapshot(server).protocol());
    }

    @Override
    public String versionsText(final String server) {
        final Optional<GroupInfo> group = this.groups.groupOf(server);
        if (group.isEmpty()) {
            return "";
        }
        if (group.get().versions().auto()) {
            final ServerSnapshot snapshot = this.states.snapshot(server);
            final com.velocitypowered.api.network.ProtocolVersion known = snapshot.protocol() < 0 ? null
                : com.velocitypowered.api.network.ProtocolVersion.getProtocolVersion(snapshot.protocol());
            if (known != null && !known.isUnknown()) {
                return known.getMostRecentSupportedVersion();
            }
            return snapshot.version() == null ? "" : snapshot.version();
        }
        return group.get().versions().text();
    }

    @Override
    public ServerSnapshot state(final String server) {
        return this.states.snapshot(server);
    }

    @Override
    public GroupSnapshot groupState(final String group) {
        final List<ServerSnapshot> servers = new ArrayList<>();
        for (final String server : this.resolve(group)) {
            servers.add(this.states.snapshot(server));
        }
        return combine(group, servers, this.groupOverride(group));
    }

    /** Rule 8: the best state of the servers (enum order), unless a state source set one on the group. */
    static GroupSnapshot combine(final String group, final List<ServerSnapshot> servers, final @Nullable ServerState override) {
        int online = 0;
        int max = 0;
        Instant eta = null;
        ServerSnapshot best = null;
        for (final ServerSnapshot server : servers) {
            online += server.online();
            max += server.max();
            if (server.eta() != null && (eta == null || server.eta().isBefore(eta))) {
                eta = server.eta();
            }
            if (best == null || server.state().ordinal() < best.state().ordinal()) {
                best = server;
            }
        }
        final ServerState state = override != null ? override : best == null ? ServerState.UNKNOWN : best.state();
        final PlayerCause cause = override != null || best == null ? PlayerCause.NONE : best.playerCause();
        final Instant shownEta = state == ServerState.RESTARTING || state == ServerState.CRASHED ? eta : null;
        return new GroupSnapshot(group, state, shownEta, cause, online, max, servers);
    }

    private @Nullable ServerState groupOverride(final String group) {
        final Map<String, GroupOverride> byGroup = this.groupOverrides.get(group);
        if (byGroup == null || byGroup.isEmpty()) {
            return null;
        }
        return byGroup.values().stream().max(Comparator.comparingInt(GroupOverride::priority)).map(GroupOverride::state).orElse(null);
    }

    @Override
    public List<ServerSnapshot> states() {
        return this.states.snapshots();
    }

    @Override
    public void onStateChange(final Consumer<StateChange> listener) {
        this.listenStates(listener);
    }

    public Runnable listenStates(final Consumer<StateChange> listener) {
        return this.states.listen(listener);
    }

    @Override
    public void onKick(final Consumer<KickEvent> listener) {
        this.listenKicks(listener);
    }

    public Runnable listenKicks(final Consumer<KickEvent> listener) {
        this.kickListeners.add(listener);
        return () -> this.kickListeners.remove(listener);
    }

    @Override
    public void reportKick(final KickEvent kick) {
        switch (kick.kind()) {
            case CRASH -> this.states.crash(kick.server());
            case RESTART -> this.states.restartKick(kick.server());
            case REAL -> { }
        }
        for (final Consumer<KickEvent> listener : this.kickListeners) {
            try {
                listener.accept(kick);
            } catch (final RuntimeException e) {
                this.logger.error("A kick listener failed", e);
            }
        }
    }

    @Override
    public StateSource registerStateSource(final String name, final int priority) {
        return this.addStateSource(name, priority).source();
    }

    /** A registered source and the action that removes it and everything it set. */
    public record Registered(StateSource source, Runnable remove) {
    }

    public Registered addStateSource(final String name, final int priority) {
        if (this.sources.putIfAbsent(name, new Prioritized(name, priority)) != null) {
            throw new IllegalStateException("a state source named " + name + " is already registered");
        }
        final java.util.Set<String> touched = ConcurrentHashMap.newKeySet();
        final StateSource source = new StateSource() {
            @Override
            public void set(final String serverOrGroup, final ServerState state, final @Nullable String note) {
                touched.add(serverOrGroup);
                if (NetworkImpl.this.groups.group(serverOrGroup).isPresent()) {
                    NetworkImpl.this.groupOverrides.computeIfAbsent(serverOrGroup, g -> new ConcurrentHashMap<>())
                        .put(name, new GroupOverride(name, state, note, priority));
                } else {
                    NetworkImpl.this.states.override(serverOrGroup, name, state, note, priority);
                }
            }

            @Override
            public void clear(final String serverOrGroup) {
                final Map<String, GroupOverride> byGroup = NetworkImpl.this.groupOverrides.get(serverOrGroup);
                if (byGroup != null) {
                    byGroup.remove(name);
                }
                NetworkImpl.this.states.clearOverride(serverOrGroup, name);
            }
        };
        final Runnable remove = () -> {
            touched.forEach(source::clear);
            this.sources.remove(name);
        };
        return new Registered(source, remove);
    }

    @Override
    public void addMotdProvider(final MotdProvider provider) {
        this.addMotd(provider);
    }

    public Runnable addMotd(final MotdProvider provider) {
        this.motd.add(provider);
        return () -> this.motd.remove(provider);
    }

    /** The providers, highest priority first. */
    public List<MotdProvider> motdProviders() {
        final List<MotdProvider> sorted = new ArrayList<>(this.motd);
        sorted.sort(Comparator.comparingInt(MotdProvider::priority).reversed());
        return sorted;
    }
}
