package de.drhadrian.oNetwork.bridge;

import de.drhadrian.oNetwork.api.network.GroupInfo;
import de.drhadrian.oNetwork.api.network.GroupSnapshot;
import de.drhadrian.oNetwork.api.network.ServerState;
import de.drhadrian.oNetwork.api.network.StateChange;
import de.drhadrian.oNetwork.network.NetworkImpl;
import de.drhadrian.oNetwork.pelican.PelicanClient;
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
import java.util.concurrent.CompletableFuture;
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
        /** From {@code hello}: null until a hello came. */
        volatile @Nullable Boolean requests;
        volatile @Nullable String requestsWhy;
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
                         @Nullable String bridgeVersion, @Nullable String nameWarning, @Nullable Instant lastMessage, boolean subscribed,
                         @Nullable Boolean requests, @Nullable String requestsWhy) {

        public long droppedTotal() {
            return this.dropped.values().stream().mapToLong(Long::longValue).sum() + this.rateLimited;
        }
    }

    /** Pelican's power actions, as far as the bridge service needs them (the core passes the current client). */
    public interface Power {
        boolean canPower(String server);

        CompletableFuture<PelicanClient.PowerResult> power(String server, PelicanClient.Signal signal);
    }

    /** What happened to a request for one server; {@code detail} is plain text for staff (never secret). */
    public enum Kind {
        /** The request went to the bridge; its answer comes later. */
        SENT,
        /** Nobody is on the server: Pelican was asked right away (decision 20 Dec). */
        PELICAN_NOW,
        /** {@code ONETWORK_BRIDGE_SECRET} isn't set on the proxy. */
        NO_SECRET,
        /** The server's bridge said in {@code hello} that it doesn't act on requests ({@code detail}: why). */
        BRIDGE_OFF,
        /** The server isn't mapped in {@code pelican.servers} (or Pelican is off): nothing could restart or stop it at the end. */
        NOT_MAPPED,
        /** The bridge started the countdown. */
        SCHEDULED,
        /** The bridge refused ({@code detail}: why). */
        REJECTED,
        /** No answer from the bridge within 10 s. */
        NO_ANSWER,
        /** A cancel went to the bridge. */
        CANCEL_SENT,
        /** The bridge cancelled the countdown. */
        CANCELLED,
        /** Nobody is on the server: the countdown is cancelled on the proxy (Pelican is never called for it). */
        CANCELLED_HERE,
        /** No countdown runs there. */
        NO_COUNTDOWN,
        /** The running countdown is the other action ({@code detail}: restart or stop); nothing was cancelled. */
        WRONG_ACTION,
        /** Another countdown replaced this one (nothing is called for it). */
        REPLACED,
        /** The server was really seen down before the countdown ended (crash, stop, restart): it is over, nothing is called. */
        OVER,
        /** Another power action for the server was sent: this countdown is over, nothing is called for it. */
        SUPERSEDED,
        /** Pelican accepted the power action. */
        POWER_OK,
        /** Pelican refused or didn't answer ({@code detail}). */
        POWER_FAILED
    }

    public record Report(String server, Kind kind, @Nullable String detail) {
    }

    /** Where the reports of a staff action go (the command's sender); called on any thread. */
    @FunctionalInterface
    public interface Reporter {
        void report(Report report);
    }

    /** A countdown the proxy asked for: at its end, the proxy calls Pelican (PROTOCOL.md §6). */
    private static final class ProxyCountdown {
        final String server;
        final String id;
        final BridgeMessage.Action action;
        final String actor;
        final Reporter reporter;
        final Instant requestedAt;
        /** The order of the requests; two can have the same time (F10). */
        final long order;
        @Nullable Instant eta;
        boolean confirmed;
        /** When the bridge first confirmed it: the server was alive then. An update with the same id doesn't move it (F9). */
        @Nullable Instant confirmedAt;
        boolean cancelled;
        /** Over: nothing will be called for it any more (cancelled, replaced, refused, over, superseded or called). */
        boolean done;
        /** "No answer" was reported (a late answer still arms it: F2). */
        boolean unanswered;
        /** Staff were told it was cancelled (F5: once, after the bridge confirmed). */
        boolean cancelReported;

        ProxyCountdown(final String server, final String id, final BridgeMessage.Action action, final String actor, final Reporter reporter,
                       final Instant requestedAt, final long order) {
            this.server = server;
            this.id = id;
            this.action = action;
            this.actor = actor;
            this.reporter = reporter;
            this.requestedAt = requestedAt;
            this.order = order;
        }
    }

    /** A cancel the proxy sent, waiting for an answer. */
    private record PendingCancel(String server, String countdown, Reporter reporter) {
    }

    static final Duration ANSWER_WAIT = Duration.ofSeconds(10);
    static final Duration FORGET_AFTER = Duration.ofHours(25);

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
    private final @Nullable BridgeSigner signer;
    private final Power power;
    /** Countdowns the proxy asked for, by id (kept a while after they ended, to answer late messages). */
    private final Map<String, ProxyCountdown> countdowns = new ConcurrentHashMap<>();
    /** Counts the countdown requests, for their order. */
    private final AtomicLong requests = new AtomicLong();
    /** Cancels the proxy sent, by the cancel request's id. */
    private final Map<String, PendingCancel> cancels = new ConcurrentHashMap<>();

    /**
     * @param signer signs requests with the shared secret; null when {@code ONETWORK_BRIDGE_SECRET} isn't set
     *               (then no request is sent)
     */
    public BridgeService(final NetworkImpl network, final Predicate<String> registered, final Sender sender, final @Nullable BridgeSigner signer,
                         final Power power, final Clock clock, final Logger logger) {
        this.network = network;
        this.states = network.stateStore();
        this.registered = registered;
        this.sender = sender;
        this.signer = signer;
        this.power = power;
        this.clock = clock;
        this.logger = logger;
    }

    /** Whether requests can be signed (the secret is set). */
    public boolean canSign() {
        return this.signer != null;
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
                stats.nameWarning = hello.server() == null || hello.server().equals(server) ? null
                    : "its bridge calls itself \"" + hello.server() + "\" (the proxy uses " + server + ")";
                stats.requests = hello.requests();
                stats.requestsWhy = hello.requests() ? null : hello.why() == null ? "not configured" : hello.why();
            }
            case BridgeMessage.CountdownScheduled scheduled -> this.scheduled(server, scheduled);
            case BridgeMessage.CountdownCancelled cancelled -> this.cancelled(server, cancelled.id());
            case BridgeMessage.CountdownEnded ended -> {
                this.states.countdownEnded(server, ended.id());
                final ProxyCountdown ours = this.countdowns.get(ended.id());
                if (ours != null && ours.server.equals(server)) {
                    // A real down before the end makes it over (F1); otherwise this is the end.
                    this.countdownTick(this.clock.instant());
                    this.callPelican(ours);
                }
            }
            case BridgeMessage.RequestRejected rejected -> this.rejected(server, rejected);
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

    private void scheduled(final String server, final BridgeMessage.CountdownScheduled scheduled) {
        final boolean update = scheduled.id().equals(this.states.countdown(server));
        this.states.countdownScheduled(server, scheduled.id(), scheduled.action() == BridgeMessage.Action.STOP, scheduled.seconds());
        final Instant now = this.clock.instant();
        final Instant eta = now.plusSeconds(scheduled.seconds());
        final ProxyCountdown ours = this.countdowns.get(scheduled.id());
        // Any other countdown of ours on this server is replaced: nothing is called for it. Not a request the bridge
        // hasn't answered yet, if this is only an update or the answer to an older request: its own answer follows (F10).
        for (final ProxyCountdown other : this.countdowns.values()) {
            if (other.server.equals(server) && !other.id.equals(scheduled.id()) && !other.done && !other.cancelled) {
                synchronized (other) {
                    if (!other.confirmed && (update || ours != null && other.order > ours.order)) {
                        continue;
                    }
                    other.done = true;
                }
                other.reporter.report(new Report(server, Kind.REPLACED, scheduled.id()));
                this.logger.info("{}'s countdown {} on {} was replaced by countdown {}.", other.actor, other.id, server, scheduled.id());
            }
        }
        if (ours == null || !ours.server.equals(server)) {
            return;
        }
        final boolean resend;
        final boolean first;
        synchronized (ours) {
            resend = ours.cancelled;
            if (ours.done && !resend) {
                return;
            }
            ours.eta = eta;
            first = !ours.confirmed;
            ours.confirmed = true;
            if (first) {
                ours.confirmedAt = now;
            }
        }
        if (resend) {
            // We cancelled it while nobody could hear us: say it again (PROTOCOL.md §6).
            this.sendCancel(server, ours.id, ours.reporter);
        } else if (first) {
            ours.reporter.report(new Report(server, Kind.SCHEDULED, scheduled.id()));
        }
    }

    private void cancelled(final String server, final String id) {
        this.states.restartCancelled(server, id);
        final ProxyCountdown candidate = this.countdowns.get(id);
        final ProxyCountdown ours = candidate != null && candidate.server.equals(server) ? candidate : null;
        // F5: whoever asked for the cancel is told it worked; with no cancel of ours, the countdown's owner is.
        final List<PendingCancel> asked = new ArrayList<>();
        this.cancels.values().removeIf(cancel -> {
            if (cancel.server().equals(server) && cancel.countdown().equals(id)) {
                asked.add(cancel);
                return true;
            }
            return false;
        });
        boolean tellOwner = false;
        if (ours != null) {
            synchronized (ours) {
                final boolean already = ours.cancelReported;
                tellOwner = !already && asked.isEmpty() && !ours.done;
                if (!already && (!asked.isEmpty() || tellOwner)) {
                    ours.cancelReported = true;
                } else if (already) {
                    asked.clear();
                }
                ours.cancelled = true;
                ours.done = true;
            }
        }
        for (final PendingCancel cancel : asked) {
            cancel.reporter().report(new Report(server, Kind.CANCELLED, id));
        }
        if (tellOwner) {
            ours.reporter.report(new Report(server, Kind.CANCELLED, id));
        }
    }

    private void rejected(final String server, final BridgeMessage.RequestRejected rejected) {
        final ProxyCountdown ours = this.countdowns.get(rejected.id());
        if (ours != null && ours.server.equals(server)) {
            synchronized (ours) {
                ours.done = true;
            }
            this.logger.warn("The bridge on {} refused {}'s {} request {}: {}", server, ours.actor, ours.action.wire(), ours.id, rejected.why().wire());
            ours.reporter.report(new Report(server, Kind.REJECTED, rejected.why().wire()));
            return;
        }
        final PendingCancel cancel = this.cancels.remove(rejected.id());
        if (cancel != null && cancel.server().equals(server)) {
            this.logger.warn("The bridge on {} refused the cancel of {}: {}", server, cancel.countdown(), rejected.why().wire());
            cancel.reporter().report(new Report(server, rejected.why() == BridgeMessage.Why.UNKNOWN_COUNTDOWN ? Kind.NO_COUNTDOWN : Kind.REJECTED,
                rejected.why().wire()));
            return;
        }
        this.logger.warn("The bridge on {} refused request {}: {}", server, rejected.id(), rejected.why().wire());
    }

    /**
     * {@code /network restart|stop}: asks the bridge of each server to run a countdown; at its end the proxy
     * calls Pelican. A server nobody is on is restarted or stopped through Pelican right away.
     *
     * @return one immediate report per server; later ones go to {@code reporter}
     */
    public List<Report> requestCountdown(final List<String> servers, final BridgeMessage.Action action, final int seconds,
                                         final @Nullable String reason, final String actor, final Reporter reporter) {
        final List<Report> reports = new ArrayList<>();
        for (final String server : servers) {
            reports.add(this.requestCountdown(server, action, seconds, reason, actor, reporter));
        }
        return reports;
    }

    private Report requestCountdown(final String server, final BridgeMessage.Action action, final int seconds, final @Nullable String reason,
                                    final String actor, final Reporter reporter) {
        if (!this.power.canPower(server)) {
            return new Report(server, Kind.NOT_MAPPED, null);
        }
        final ServerStats stats = this.stats.get(server);
        if (stats != null && Boolean.FALSE.equals(stats.requests)) {
            return new Report(server, Kind.BRIDGE_OFF, stats.requestsWhy);
        }
        final BridgeSigner sign = this.signer;
        if (sign == null) {
            return new Report(server, Kind.NO_SECRET, null);
        }
        final String id = newId("r");
        final ProxyCountdown countdown = new ProxyCountdown(server, id, action, actor, reporter, this.clock.instant(),
            this.requests.incrementAndGet());
        this.countdowns.put(id, countdown);
        final BridgeMessage.CountdownRequest request = sign.countdown(server, id, action, seconds, reason, this.clock.instant().getEpochSecond());
        if (this.send(server, request)) {
            this.logger.info("{} asked {} to {} in {} s{} (countdown {}).", actor, server, action.wire(), seconds,
                reason == null ? "" : " (" + reason + ")", id);
            return new Report(server, Kind.SENT, id);
        }
        // Nobody is on the server: nobody to warn, so Pelican now (decision 20 Dec).
        synchronized (countdown) {
            countdown.confirmed = true;
        }
        this.logger.info("{} asked {} to {}; nobody is on it, so Pelican does it now.", actor, server, action.wire());
        this.countdowns.remove(id);
        this.powerSent(server, actor);
        this.countdowns.put(id, countdown);
        this.callPelican(countdown);
        return new Report(server, Kind.PELICAN_NOW, id);
    }

    /** {@code /network restart|stop cancel}: cancels the running countdown of each server; Pelican is never called for it. */
    public List<Report> requestCancel(final List<String> servers, final BridgeMessage.Action action, final String actor, final Reporter reporter) {
        final List<Report> reports = new ArrayList<>();
        for (final String server : servers) {
            final String id = this.states.countdown(server);
            if (id == null) {
                reports.add(new Report(server, Kind.NO_COUNTDOWN, null));
                continue;
            }
            final ProxyCountdown ours = this.countdowns.get(id);
            // F5: "restart cancel" only cancels a restart, "stop cancel" only a stop.
            final BridgeMessage.Action running = ours != null ? ours.action
                : this.states.countdownIsStop(server) ? BridgeMessage.Action.STOP : BridgeMessage.Action.RESTART;
            if (running != action) {
                reports.add(new Report(server, Kind.WRONG_ACTION, running.wire()));
                continue;
            }
            if (ours != null) {
                synchronized (ours) {
                    ours.cancelled = true;
                    ours.done = true;
                }
            }
            this.logger.info("{} cancelled the countdown {} on {}.", actor, id, server);
            if (this.signer == null) {
                reports.add(new Report(server, ours != null ? Kind.CANCELLED_HERE : Kind.NO_SECRET, id));
                if (ours != null) {
                    this.states.restartCancelled(server, id);
                }
                continue;
            }
            if (this.sendCancel(server, id, reporter)) {
                reports.add(new Report(server, Kind.CANCEL_SENT, id));
            } else {
                // Nobody can hear it; ours never reach Pelican now. The bridge gets the cancel again when it speaks.
                this.states.restartCancelled(server, id);
                reports.add(new Report(server, ours != null ? Kind.CANCELLED_HERE : Kind.NO_COUNTDOWN, id));
            }
        }
        return reports;
    }

    private boolean sendCancel(final String server, final String countdown, final Reporter reporter) {
        final BridgeSigner sign = this.signer;
        if (sign == null) {
            return false;
        }
        final String id = newId("c");
        this.cancels.put(id, new PendingCancel(server, countdown, reporter));
        final boolean sent = this.send(server, sign.cancel(server, id, countdown, this.clock.instant().getEpochSecond()));
        if (!sent) {
            this.cancels.remove(id);
        }
        return sent;
    }

    /** Another power action for {@code server} was sent (start, or a restart/stop through Pelican at once). */
    public void powerSent(final String server, final String actor) {
        for (final ProxyCountdown countdown : List.copyOf(this.countdowns.values())) {
            if (!countdown.server.equals(server)) {
                continue;
            }
            synchronized (countdown) {
                if (countdown.done) {
                    continue;
                }
                countdown.done = true;
            }
            this.logger.info("{}'s countdown {} on {} is over: {} sent another power action for it.", countdown.actor, countdown.id, server, actor);
            countdown.reporter.report(new Report(server, Kind.SUPERSEDED, actor));
        }
    }

    /** Pelican's restart or stop at the end of one of our countdowns: once, never after a cancel. */
    private void callPelican(final ProxyCountdown countdown) {
        synchronized (countdown) {
            if (countdown.cancelled || countdown.done) {
                return;
            }
            countdown.done = true;
        }
        final PelicanClient.Signal signal = countdown.action == BridgeMessage.Action.STOP ? PelicanClient.Signal.STOP : PelicanClient.Signal.RESTART;
        this.power.power(countdown.server, signal).whenComplete((result, error) -> {
            final PelicanClient.PowerResult outcome = error != null || result == null
                ? new PelicanClient.PowerResult(false, "error " + (error == null ? "" : error.getClass().getSimpleName())) : result;
            if (outcome.ok()) {
                this.logger.info("Pelican: {} of {} for {} (countdown {}) accepted.", signal.name().toLowerCase(Locale.ROOT), countdown.server,
                    countdown.actor, countdown.id);
            }
            countdown.reporter.report(new Report(countdown.server, outcome.ok() ? Kind.POWER_OK : Kind.POWER_FAILED, outcome.detail()));
        });
    }

    private static String newId(final String prefix) {
        return prefix + "-" + Long.toHexString(ThreadLocalRandom.current().nextLong() & 0xFFFFFFFFFFFFL);
    }

    /** Every second: our countdowns that ended (by their ETA) or got no answer; then the states push. */
    private void countdownTick(final Instant now) {
        for (final ProxyCountdown countdown : List.copyOf(this.countdowns.values())) {
            final boolean noAnswer;
            final boolean due;
            final boolean over;
            final Instant down = this.states.lastDown(countdown.server);
            synchronized (countdown) {
                noAnswer = !countdown.confirmed && !countdown.done && !countdown.unanswered
                    && Duration.between(countdown.requestedAt, now).compareTo(ANSWER_WAIT) > 0;
                if (noAnswer) {
                    countdown.unanswered = true;
                }
                // F1: really seen down after the bridge's first answer and before the end: the countdown is over.
                // Not after the request: until the answer one slow ping counts as down, but the answer proves it lived (F9).
                over = countdown.confirmedAt != null && !countdown.done && down != null && down.isAfter(countdown.confirmedAt)
                    && (countdown.eta == null || down.isBefore(countdown.eta));
                if (over) {
                    countdown.done = true;
                }
                due = !over && countdown.confirmed && !countdown.done && !countdown.cancelled && countdown.eta != null && !now.isBefore(countdown.eta);
            }
            if (over) {
                this.logger.warn("{} went down before {}'s {} countdown {} ended: it is over, Pelican won't be called for it.", countdown.server,
                    countdown.actor, countdown.action.wire(), countdown.id);
                countdown.reporter.report(new Report(countdown.server, Kind.OVER, null));
            } else if (noAnswer) {
                this.logger.warn("No answer from the bridge on {} to {}'s {} request {}.", countdown.server, countdown.actor, countdown.action.wire(),
                    countdown.id);
                countdown.reporter.report(new Report(countdown.server, Kind.NO_ANSWER, null));
            } else if (due) {
                this.callPelican(countdown);
            }
            if (Duration.between(countdown.requestedAt, now).compareTo(FORGET_AFTER) > 0) {
                this.countdowns.remove(countdown.id);
            }
        }
        if (this.cancels.size() > 1000) {
            this.cancels.clear();
        }
    }

    /** Runs every second: sends {@code states} to subscribers when something changed (≤ 1/s) or every 15 s. */
    public void tick() {
        final Instant now = this.clock.instant();
        this.countdownTick(now);
        if (this.subscribers.isEmpty()) {
            return;
        }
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
                stats.lastMessage, this.subscribers.contains(server), stats.requests, stats.requestsWhy));
        });
        return result;
    }

    public boolean subscribed(final String server) {
        return this.subscribers.contains(server);
    }
}
