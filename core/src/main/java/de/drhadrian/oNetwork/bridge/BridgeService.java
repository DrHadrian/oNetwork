package de.drhadrian.oNetwork.bridge;

import de.drhadrian.oNetwork.api.network.GroupInfo;
import de.drhadrian.oNetwork.api.network.GroupSnapshot;
import de.drhadrian.oNetwork.api.network.ServerState;
import de.drhadrian.oNetwork.api.network.StateChange;
import de.drhadrian.oNetwork.network.NetworkImpl;
import de.drhadrian.oNetwork.state.ServerStates;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Predicate;

/**
 * The proxy side of PROTOCOL.md, independent of Velocity (the {@code PluginMessageEvent} adapter in
 * {@link BridgeListener} calls {@link #fromPlayer} and {@link #fromServer}). Thread-safe.
 *
 * <p>Security (B1, PROTOCOL.md §2): a message from a player is dropped and logged at most once per player
 * per minute; a message from a backend is identified only by the connection's server, rate limited
 * (30 per 10 s per server) and never forwarded.
 */
public final class BridgeService {

    /** Sends a message to a backend; false when it couldn't (nobody on it). */
    @FunctionalInterface
    public interface Sender {
        boolean send(String server, byte[] data);
    }

    /** Per-server counts and notes for /network status. */
    public static final class ServerStats {
        final Map<BridgeCodec.Problem, AtomicLong> dropped = new EnumMap<>(BridgeCodec.Problem.class);
        final AtomicLong accepted = new AtomicLong();
        final AtomicLong rateLimited = new AtomicLong();
        volatile @Nullable String bridgeVersion;
        volatile @Nullable String nameWarning;
        volatile @Nullable Instant lastMessage;
        final Set<Integer> loggedVersions = ConcurrentHashMap.newKeySet();
        final ArrayDeque<Instant> window = new ArrayDeque<>();

        ServerStats() {
            for (final BridgeCodec.Problem problem : BridgeCodec.Problem.values()) {
                this.dropped.put(problem, new AtomicLong());
            }
        }
    }

    /** What /network status shows for one server. */
    public record Status(String server, long accepted, long rateLimited, Map<BridgeCodec.Problem, Long> dropped,
                         @Nullable String bridgeVersion, @Nullable String nameWarning, @Nullable Instant lastMessage, boolean subscribed) {

        public long droppedTotal() {
            return this.dropped.values().stream().mapToLong(Long::longValue).sum() + this.rateLimited;
        }
    }

    /** The answer of {@link #requestRestart} for one server. */
    public record RequestResult(String server, boolean sent, @Nullable String id) {
    }

    static final int RATE_LIMIT = 30;
    static final Duration RATE_WINDOW = Duration.ofSeconds(10);
    static final Duration PLAYER_LOG_EVERY = Duration.ofMinutes(1);
    static final Duration STATES_EVERY = Duration.ofSeconds(1);
    static final Duration STATES_REFRESH = Duration.ofSeconds(15);

    private final NetworkImpl network;
    private final ServerStates states;
    private final Predicate<String> registered;
    private final Sender sender;
    private final Clock clock;
    private final Logger logger;
    private final Map<String, ServerStats> stats = new ConcurrentHashMap<>();
    private final Map<UUID, Instant> playerLogged = new ConcurrentHashMap<>();
    private final AtomicLong playerDropped = new AtomicLong();
    private final Set<String> subscribers = ConcurrentHashMap.newKeySet();
    private final Map<String, Instant> lastPush = new ConcurrentHashMap<>();
    private final AtomicBoolean dirty = new AtomicBoolean(true);

    public BridgeService(final NetworkImpl network, final Predicate<String> registered, final Sender sender, final Clock clock, final Logger logger) {
        this.network = network;
        this.states = network.stateStore();
        this.registered = registered;
        this.sender = sender;
        this.clock = clock;
        this.logger = logger;
    }

    /** Hook for state changes: marks the {@code states} push dirty and ends subscriptions of servers that went down. */
    public void stateChanged(final StateChange change) {
        this.dirty.set(true);
        final ServerState after = change.after().state();
        if (after == ServerState.OFFLINE || after == ServerState.CRASHED || after == ServerState.STOPPING || after == ServerState.STARTING
            || change.before().state() == ServerState.RESTARTING && after == ServerState.ONLINE) {
            this.subscribers.remove(change.after().server());
        }
    }

    // ---- incoming ----------------------------------------------------------------------------

    /** A message on {@code onetwork:bridge} from a player's client: dropped (the caller marks it handled). */
    public void fromPlayer(final UUID player, final String name) {
        this.playerDropped.incrementAndGet();
        final Instant now = this.clock.instant();
        final Instant last = this.playerLogged.get(player);
        if (last == null || Duration.between(last, now).compareTo(PLAYER_LOG_EVERY) >= 0) {
            this.playerLogged.put(player, now);
            this.logger.warn("Dropped a bridge message sent by player {} ({}): only backends may use onetwork:bridge.", name, player);
        }
        if (this.playerLogged.size() > 10_000) {
            this.playerLogged.entrySet().removeIf(entry -> Duration.between(entry.getValue(), now).compareTo(PLAYER_LOG_EVERY) > 0);
        }
    }

    /** A message from the backend {@code server} (the name of the connection it came on). */
    public void fromServer(final String server, final byte[] data) {
        if (!this.registered.test(server)) {
            return;
        }
        final ServerStats stats = this.stats.computeIfAbsent(server, s -> new ServerStats());
        final Instant now = this.clock.instant();
        synchronized (stats.window) {
            while (!stats.window.isEmpty() && Duration.between(stats.window.peekFirst(), now).compareTo(RATE_WINDOW) >= 0) {
                stats.window.pollFirst();
            }
            if (stats.window.size() >= RATE_LIMIT) {
                stats.rateLimited.incrementAndGet();
                return;
            }
            stats.window.addLast(now);
        }
        final BridgeCodec.Decoded decoded = BridgeCodec.decode(data);
        if (decoded instanceof final BridgeCodec.Decoded.Rejected rejected) {
            stats.dropped.get(rejected.problem()).incrementAndGet();
            if (rejected.problem() == BridgeCodec.Problem.UNKNOWN_VERSION) {
                if (stats.loggedVersions.add(rejected.version())) {
                    this.logger.warn("Server {} speaks bridge protocol {}, this oNetwork speaks {}: its messages are ignored. Update oNetwork or its bridge.",
                        server, rejected.version(), BridgeCodec.VERSION);
                }
            } else {
                this.logger.debug("Dropped a bridge message from {}: {}", server, rejected.detail());
            }
            return;
        }
        final BridgeMessage message = ((BridgeCodec.Decoded.Ok) decoded).message();
        if (!(message instanceof final BridgeMessage.FromBackend fromBackend)) {
            stats.dropped.get(BridgeCodec.Problem.INVALID).incrementAndGet();
            return;
        }
        stats.accepted.incrementAndGet();
        stats.lastMessage = now;
        switch (fromBackend) {
            case BridgeMessage.Hello hello -> {
                stats.bridgeVersion = hello.bridge();
                stats.nameWarning = hello.server().equals(server) ? null
                    : "its bridge calls itself \"" + hello.server() + "\" (the proxy uses " + server + ")";
            }
            case BridgeMessage.RestartScheduled scheduled -> this.states.restartScheduled(server, scheduled.id(), scheduled.seconds());
            case BridgeMessage.RestartCancelled cancelled -> this.states.restartCancelled(server, cancelled.id());
            case BridgeMessage.CountdownEnded ended -> this.states.countdownEnded(server, ended.id());
            case BridgeMessage.Stopping stopping -> {
                this.states.stopping(server, "bridge");
                this.subscribers.remove(server);
            }
            case BridgeMessage.SubscribeStates subscribe -> {
                this.subscribers.add(server);
                this.lastPush.remove(server);
            }
        }
    }

    // ---- outgoing ----------------------------------------------------------------------------

    /**
     * Asks every server of {@code serverOrGroup} to start a countdown (N2): each gets its own request id.
     *
     * @return one result per server: sent, or unreachable (nobody on it)
     */
    public List<RequestResult> requestRestart(final List<String> servers, final int seconds, final @Nullable String reason) {
        final List<RequestResult> results = new ArrayList<>();
        for (final String server : servers) {
            final String id = "r-" + Long.toHexString(ThreadLocalRandom.current().nextLong() & 0xFFFFFFFFFFL);
            final boolean sent = this.send(server, new BridgeMessage.RestartRequest(id, seconds, reason));
            results.add(new RequestResult(server, sent, sent ? id : null));
        }
        return results;
    }

    /** Asks every server with an active countdown to cancel it. */
    public List<RequestResult> requestCancel(final List<String> servers) {
        final List<RequestResult> results = new ArrayList<>();
        for (final String server : servers) {
            final String id = this.states.countdown(server);
            if (id == null) {
                results.add(new RequestResult(server, false, null));
                continue;
            }
            results.add(new RequestResult(server, this.send(server, new BridgeMessage.CancelRequest(id)), id));
        }
        return results;
    }

    /** Runs every second: sends {@code states} to subscribers when something changed (≤ 1/s) or every 15 s. */
    public void tick() {
        if (this.subscribers.isEmpty()) {
            return;
        }
        final Instant now = this.clock.instant();
        final boolean changed = this.dirty.getAndSet(false);
        byte[] data = null;
        for (final String server : List.copyOf(this.subscribers)) {
            final Instant last = this.lastPush.get(server);
            final boolean due = last == null || changed && Duration.between(last, now).compareTo(STATES_EVERY) >= 0
                || Duration.between(last, now).compareTo(STATES_REFRESH) >= 0;
            if (!due) {
                if (changed) {
                    this.dirty.set(true);
                }
                continue;
            }
            if (data == null) {
                data = BridgeCodec.encode(this.statesMessage(now));
            }
            if (this.sendRaw(server, data)) {
                this.lastPush.put(server, now);
            }
        }
    }

    BridgeMessage.States statesMessage(final Instant now) {
        final List<BridgeMessage.GroupState> groups = new ArrayList<>();
        for (final GroupInfo group : this.network.groups()) {
            if (groups.size() >= BridgeCodec.MAX_GROUPS) {
                break;
            }
            final GroupSnapshot snapshot = this.network.groupState(group.name());
            groups.add(new BridgeMessage.GroupState(group.name(), group.displayName(), group.role().name().toLowerCase(Locale.ROOT),
                snapshot.state().name(), snapshot.eta() == null ? null : snapshot.eta().getEpochSecond(), snapshot.online(), snapshot.max()));
        }
        return new BridgeMessage.States(now.getEpochSecond(), groups);
    }

    private boolean send(final String server, final BridgeMessage message) {
        return this.sendRaw(server, BridgeCodec.encode(message));
    }

    private boolean sendRaw(final String server, final byte[] data) {
        try {
            return this.registered.test(server) && this.sender.send(server, data);
        } catch (final RuntimeException e) {
            this.logger.warn("Sending a bridge message to {} failed: {}", server, e.toString());
            return false;
        }
    }

    // ---- status ------------------------------------------------------------------------------

    public long playerMessagesDropped() {
        return this.playerDropped.get();
    }

    public List<Status> status() {
        final List<Status> result = new ArrayList<>();
        new java.util.TreeMap<>(this.stats).forEach((server, stats) -> {
            final Map<BridgeCodec.Problem, Long> dropped = new EnumMap<>(BridgeCodec.Problem.class);
            stats.dropped.forEach((problem, count) -> dropped.put(problem, count.get()));
            result.add(new Status(server, stats.accepted.get(), stats.rateLimited.get(), dropped, stats.bridgeVersion, stats.nameWarning,
                stats.lastMessage, this.subscribers.contains(server)));
        });
        return result;
    }

    public boolean subscribed(final String server) {
        return this.subscribers.contains(server);
    }
}
