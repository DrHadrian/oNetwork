package de.drhadrian.oNetwork.state;

import de.drhadrian.oNetwork.api.network.PlayerCause;
import de.drhadrian.oNetwork.api.network.ServerState;
import de.drhadrian.oNetwork.api.server.Reachability;
import org.jspecify.annotations.Nullable;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Everything the sources told about one server, each fact with its time, and the rules that turn them
 * into a state (plan review C1). Not thread-safe by itself: {@link ServerStates} calls it under the
 * server's lock.
 *
 * <p>The rules, in order:
 * <ol>
 *   <li>A registered state source (maintenance) wins over everything.</li>
 *   <li>An announced restart is {@code RESTARTING} (with ETA) until the server was seen down and a ping
 *       succeeds again ({@code ONLINE}). Pings during the countdown don't clear it. Nothing went down by
 *       ETA + grace: dropped, warning. Down longer than the restart timeout: dropped, {@code OFFLINE},
 *       warning, the return offer is dropped. Cancelled: dropped.</li>
 *   <li>A crash during an announced countdown: staff see {@code CRASHED} "during an announced restart",
 *       players are told it restarts.</li>
 *   <li>A clean stop: {@code STOPPING}, then down: {@code OFFLINE} until a ping succeeds or Pelican says
 *       starting.</li>
 *   <li>Incidents: lost connection or crash kick text: {@code CRASHED}; restart kick text: an announced
 *       restart without ETA, already down. {@code CRASHED} becomes {@code STARTING} on Pelican starting,
 *       {@code ONLINE} on a ping success.</li>
 *   <li>Pelican running + failing pings: {@code STARTING}; Pelican offline + succeeding pings: the pings
 *       win, warning (mapping looks wrong).</li>
 *   <li>Pings alone: success {@code ONLINE}, failure {@code OFFLINE}, nothing yet {@code UNKNOWN}.</li>
 * </ol>
 * A ping only counts as "after" a down event when it finished more than {@code settle} (the ping timeout)
 * after it, so a ping that started before the server went down can't end a restart.
 */
final class ServerFacts {

    /** Timings of the rules. */
    record Settings(Duration restartGrace, Duration restartTimeout, Duration settle, Duration pelicanFresh) {
    }

    /** Pelican's power states. */
    enum Power { RUNNING, STARTING, STOPPING, OFFLINE }

    /** An announced restart (from the bridge, or a restart kick without ETA). */
    private static final class Announcement {
        final @Nullable String id;
        @Nullable Instant eta;
        final String source;
        /** A stop countdown (the server stays down at the end) instead of a restart. */
        boolean stop;
        @Nullable Instant downAt;
        /** {@code downAt} came only from the countdown end (no real down seen yet). */
        boolean weakDown;
        boolean countdownEnded;
        boolean crashedDuringCountdown;

        Announcement(final @Nullable String id, final @Nullable Instant eta, final String source) {
            this.id = id;
            this.eta = eta;
            this.source = source;
        }
    }

    /** A clean stop without an announcement. */
    private static final class Stop {
        final String source;
        @Nullable Instant downAt;

        Stop(final String source) {
            this.source = source;
        }
    }

    private record Override(ServerState state, @Nullable String note, int priority) {
    }

    private final String server;
    private Settings settings;
    private @Nullable Announcement announcement;
    private @Nullable Stop stop;
    private @Nullable Instant crashAt;
    private @Nullable Power power;
    private @Nullable Instant powerAt;
    private Reachability ping = Reachability.unknown();
    private final Map<String, Override> overrides = new TreeMap<>();
    /** Warnings for status, newest last (bounded). */
    private final List<String> warnings = new ArrayList<>();
    /** The last real sign that the server was down (failed ping, lost connection, crash or restart kick, a stop
     *  from the bridge or Pelican); never the countdown end alone. */
    private @Nullable Instant lastDown;
    /** Failed pings in a row (a good ping resets it). */
    private int failedPings;
    /** Set when the last announced restart timed out: the return offer is dropped. */
    private boolean restartTimedOut;

    ServerFacts(final String server, final Settings settings) {
        this.server = server;
        this.settings = settings;
    }

    void settings(final Settings fresh) {
        this.settings = fresh;
    }

    /** How long after a countdown end a ping must succeed before it counts, when no real down was seen. */
    static final Duration COUNTDOWN_SETTLE = Duration.ofSeconds(10);

    // ---- inputs ------------------------------------------------------------------------------

    /** Failed pings in a row that count as down while a countdown runs (F6). */
    static final int FAILED_PINGS_IN_COUNTDOWN = 3;

    /**
     * A ping result. {@code connected}: players connected to the server through the proxy. While a countdown
     * runs (before its end), failed pings only count as down after {@value #FAILED_PINGS_IN_COUNTDOWN} in a row
     * and only with nobody connected: one slow ping on a lagging server is no restart (F6). A failed ping with
     * players connected sets the count back to 0, so it doesn't count once the early move emptied the server (F7).
     * Until then the last good ping stays the result, so the state and the early move go on.
     */
    void ping(final Reachability result, final int connected) {
        if (result.state() != Reachability.State.DOWN || result.checkedAt() == null) {
            this.failedPings = 0;
            this.ping = result;
            return;
        }
        this.failedPings++;
        final Instant at = result.checkedAt();
        if (this.countdownRunning(at)) {
            if (connected > 0) {
                this.failedPings = 0;
            }
            if (this.failedPings < FAILED_PINGS_IN_COUNTDOWN) {
                return;
            }
        }
        this.ping = result;
        this.markDown(at);
        this.seenDown(at);
    }

    /** A countdown that hasn't reached its end yet (nothing real went down for it either). */
    private boolean countdownRunning(final Instant at) {
        final Announcement active = this.announcement;
        return active != null && active.eta != null && !active.countdownEnded && active.downAt == null && at.isBefore(active.eta);
    }

    /** {@code restart-scheduled}: same id updates the time left, a new id replaces the countdown. */
    void restartScheduled(final String id, final Instant eta) {
        this.countdownScheduled(id, false, eta);
    }

    /** {@code countdown-scheduled}: same id updates the time left (and action), a new id replaces the countdown. */
    void countdownScheduled(final String id, final boolean stop, final Instant eta) {
        if (this.announcement != null && id.equals(this.announcement.id)) {
            this.announcement.eta = eta;
            this.announcement.stop = stop;
            return;
        }
        this.announcement = new Announcement(id, eta, "bridge");
        this.announcement.stop = stop;
        // Only pings during this countdown count for it (F8).
        this.failedPings = 0;
        this.stop = null;
        this.restartTimedOut = false;
    }

    /** {@code restart-cancelled}: only for the active countdown; anything else changes nothing. */
    boolean restartCancelled(final String id) {
        if (this.announcement != null && id.equals(this.announcement.id) && this.announcement.downAt == null) {
            this.announcement = null;
            return true;
        }
        return false;
    }

    /** {@code countdown-ended}: counts as seen down. */
    void countdownEnded(final String id, final Instant at) {
        if (this.announcement != null && id.equals(this.announcement.id)) {
            this.announcement.countdownEnded = true;
            if (this.announcement.downAt == null) {
                this.announcement.downAt = at;
                this.announcement.weakDown = true;
            }
        }
    }

    /** {@code stopping} from the bridge. */
    void stopping(final Instant at, final String source) {
        this.markDown(at);
        if (this.announcement != null) {
            this.announcement.countdownEnded = true;
            this.seenDown(at);
            return;
        }
        if (this.stop == null) {
            this.stop = new Stop(source);
        }
    }

    void pelican(final Power state, final Instant at) {
        this.power = state;
        this.powerAt = at;
        if (state == Power.STOPPING || state == Power.OFFLINE) {
            this.markDown(at);
        }
        if (this.announcement != null) {
            if (state == Power.STOPPING || state == Power.OFFLINE) {
                this.seenDown(at);
            }
            return;
        }
        if (state == Power.STOPPING && this.stop == null && this.ping.state() == Reachability.State.UP) {
            this.stop = new Stop("pelican");
        }
        if (state == Power.OFFLINE) {
            this.seenDown(at);
        }
    }

    /** The connection to the server broke, or a kick said it crashed. */
    void crash(final Instant at) {
        this.markDown(at);
        final Announcement active = this.announcement;
        if (active != null) {
            if (!active.countdownEnded && active.downAt == null) {
                active.crashedDuringCountdown = true;
            }
            this.seenDown(at);
            return;
        }
        this.crashAt = at;
        this.seenDown(at);
    }

    /** A kick said the server restarts (no bridge): a restart without ETA that is already down. */
    void restartKick(final Instant at) {
        this.markDown(at);
        if (this.announcement == null) {
            this.announcement = new Announcement(null, null, "kick");
            this.restartTimedOut = false;
        }
        this.seenDown(at);
    }

    void override(final String source, final ServerState state, final @Nullable String note, final int priority) {
        this.overrides.put(source, new Override(state, note, priority));
    }

    void clearOverride(final String source) {
        this.overrides.remove(source);
    }

    /** A real sign that the server is down (not the countdown end alone). */
    private void seenDown(final Instant at) {
        if (this.announcement != null && (this.announcement.downAt == null || this.announcement.weakDown)) {
            this.announcement.downAt = at;
            this.announcement.weakDown = false;
        }
        if (this.stop != null && this.stop.downAt == null) {
            this.stop.downAt = at;
        }
    }

    // ---- the rules ---------------------------------------------------------------------------

    /** The state now. May drop expired facts (and records a warning when it does). */
    Computed compute(final Instant now) {
        final Override override = this.overrides.values().stream()
            .max(java.util.Comparator.comparingInt(Override::priority)).orElse(null);
        final boolean pingUp = this.ping.state() == Reachability.State.UP;
        final boolean pelicanFresh = this.power != null && this.powerAt != null
            && Duration.between(this.powerAt, now).compareTo(this.settings.pelicanFresh()) <= 0;

        // An announced stop that went down is a clean stop from here on (OFFLINE until started again).
        final Announcement announced = this.announcement;
        if (announced != null && announced.stop && announced.downAt != null && !announced.weakDown && !announced.crashedDuringCountdown) {
            final Stop down = new Stop(announced.source);
            down.downAt = announced.downAt;
            this.stop = down;
            this.announcement = null;
        }
        // Rule 2 bookkeeping: end, expire or time out an announcement.
        final Announcement active = this.announcement;
        if (active != null) {
            if (active.downAt != null && this.pingAfter(active.downAt, active.weakDown ? COUNTDOWN_SETTLE : this.settings.settle())) {
                this.announcement = null;
                this.crashAt = null;
                this.stop = null;
            } else if (active.downAt == null && active.eta != null && now.isAfter(active.eta.plus(this.settings.restartGrace()))) {
                this.announcement = null;
                this.warn("announced " + (active.stop ? "stop" : "restart") + " didn't happen (nothing went down by its end + "
                    + show(this.settings.restartGrace()) + ")");
            } else if (active.downAt != null && Duration.between(active.downAt, now).compareTo(this.settings.restartTimeout()) > 0) {
                this.announcement = null;
                this.restartTimedOut = true;
                this.warn("restart took longer than " + show(this.settings.restartTimeout()) + "; the return offer was dropped");
            }
        }
        // Rule 4/5 bookkeeping: a ping after the stop or crash ends it.
        if (this.stop != null && this.stop.downAt != null && this.pingAfter(this.stop.downAt, this.settings.settle())) {
            this.stop = null;
        }
        if (this.crashAt != null && this.pingAfter(this.crashAt, this.settings.settle())) {
            this.crashAt = null;
        }
        if (pingUp) {
            this.restartTimedOut = false;
        }

        final int online = pingUp ? this.ping.online() : 0;
        final int max = pingUp ? this.ping.max() : 0;
        if (override != null) {
            return this.result(override.state(), null, override.note(), PlayerCause.NONE, "source", online, max);
        }
        final Announcement current = this.announcement;
        if (current != null) {
            if (current.crashedDuringCountdown) {
                return current.stop
                    ? this.result(ServerState.CRASHED, current.eta, "during an announced stop", PlayerCause.STOP, "connection", online, max)
                    : this.result(ServerState.CRASHED, current.eta, "during an announced restart", PlayerCause.RESTART, "connection", online, max);
            }
            return current.stop
                ? this.result(ServerState.STOPPING, current.eta, null, PlayerCause.STOP, current.source, online, max)
                : this.result(ServerState.RESTARTING, current.eta, null, PlayerCause.RESTART, current.source, online, max);
        }
        if (this.stop != null) {
            if (this.stop.downAt == null) {
                return this.result(ServerState.STOPPING, null, null, PlayerCause.STOP, this.stop.source, online, max);
            }
            if (pelicanFresh && this.power == Power.STARTING && this.powerAt.isAfter(this.stop.downAt)) {
                return this.result(ServerState.STARTING, null, null, PlayerCause.STOP, "pelican", 0, 0);
            }
            return this.result(ServerState.OFFLINE, null, null, PlayerCause.STOP, this.stop.source, 0, 0);
        }
        if (this.crashAt != null) {
            if (pelicanFresh && (this.power == Power.STARTING || this.power == Power.RUNNING) && this.powerAt.isAfter(this.crashAt)) {
                return this.result(ServerState.STARTING, null, null, PlayerCause.CRASH, "pelican", 0, 0);
            }
            return this.result(ServerState.CRASHED, null, null, PlayerCause.CRASH, "connection", 0, 0);
        }
        if (pelicanFresh) {
            if ((this.power == Power.RUNNING || this.power == Power.STARTING) && this.ping.state() != Reachability.State.UP) {
                return this.result(ServerState.STARTING, null, null, PlayerCause.NONE, "pelican", 0, 0);
            }
            if (this.power == Power.OFFLINE && pingUp) {
                this.warn("Pelican says offline but the server answers pings: the Pelican mapping looks wrong");
            }
        }
        final String note = this.restartTimedOut && !pingUp ? "restart timed out" : null;
        return switch (this.ping.state()) {
            case UP -> this.result(ServerState.ONLINE, null, null, PlayerCause.NONE, "ping", online, max);
            case DOWN -> this.result(ServerState.OFFLINE, null, note, PlayerCause.NONE, "ping", 0, 0);
            case UNKNOWN -> this.result(ServerState.UNKNOWN, null, null, PlayerCause.NONE, "ping", 0, 0);
        };
    }

    /** A successful ping that finished more than {@code settle} after {@code down}. */
    private boolean pingAfter(final Instant down, final Duration settle) {
        return this.ping.state() == Reachability.State.UP && this.ping.checkedAt() != null
            && this.ping.checkedAt().isAfter(down.plus(settle));
    }

    private Computed result(final ServerState state, final @Nullable Instant eta, final @Nullable String note, final PlayerCause cause,
                            final String source, final int online, final int max) {
        return new Computed(state, eta, note, cause, source, online, max, this.ping.protocol(), this.ping.version());
    }

    /** What {@link #compute} found. */
    record Computed(ServerState state, @Nullable Instant eta, @Nullable String note, PlayerCause playerCause, String source,
                    int online, int max, int protocol, @Nullable String version) {
    }

    /** Records a warning; the same warning right after itself is recorded (and logged) once. */
    private void warn(final String warning) {
        if (!this.warnings.isEmpty() && this.warnings.getLast().equals(warning)) {
            return;
        }
        this.warnings.add(warning);
        if (this.warnings.size() > 5) {
            this.warnings.removeFirst();
            this.reported = Math.max(0, this.reported - 1);
        }
    }

    /** Warnings found so far (newest last); cleared by {@link #takeNewWarnings()}. */
    List<String> warnings() {
        return List.copyOf(this.warnings);
    }

    private int reported;

    /** Warnings added since the last call (for the log). */
    List<String> takeNewWarnings() {
        final int from = Math.min(this.reported, this.warnings.size());
        final List<String> fresh = List.copyOf(this.warnings.subList(from, this.warnings.size()));
        this.reported = this.warnings.size();
        return fresh;
    }

    private void markDown(final Instant at) {
        if (this.lastDown == null || at.isAfter(this.lastDown)) {
            this.lastDown = at;
        }
    }

    /** The last real sign that the server was down, or null. */
    @Nullable Instant lastDown() {
        return this.lastDown;
    }

    /** Whether the active countdown is a stop. */
    boolean countdownIsStop() {
        return this.announcement != null && this.announcement.stop;
    }

    /** The active countdown id, if a bridge countdown is running (tests and the restart command). */
    @Nullable String countdownId() {
        return this.announcement == null ? null : this.announcement.id;
    }

    String server() {
        return this.server;
    }

    private static String show(final Duration duration) {
        return duration.toSeconds() % 60 == 0 ? duration.toMinutes() + " min" : duration.toSeconds() + " s";
    }
}
