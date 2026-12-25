package de.drhadrian.oNetwork.state;

import de.drhadrian.oNetwork.api.network.PlayerCause;
import de.drhadrian.oNetwork.api.network.ServerSnapshot;
import de.drhadrian.oNetwork.api.network.ServerState;
import de.drhadrian.oNetwork.api.network.StateChange;
import de.drhadrian.oNetwork.api.server.Reachability;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * The state of every server, from all sources: pings, the bridge, Pelican, the connection and kick
 * texts, registered state sources. Each input is applied under the server's own lock, the state is
 * computed by {@link ServerFacts}' rules, and a change is published to the listeners (outside the lock).
 * {@link #tick()} (every second) runs the time-based rules (expiry, timeout). Thread-safe.
 */
public final class ServerStates {

    /** The timings (see {@code server-states} in config.yml). */
    public record Settings(Duration restartGrace, Duration restartTimeout, Duration settle, Duration pelicanFresh) {

        public static final Settings DEFAULTS = new Settings(Duration.ofMinutes(2), Duration.ofMinutes(10),
            Duration.ofMillis(2500), Duration.ofSeconds(30));

        ServerFacts.Settings facts() {
            return new ServerFacts.Settings(this.restartGrace, this.restartTimeout, this.settle, this.pelicanFresh);
        }
    }

    /** Pelican's power state, as the Pelican client reports it. */
    public enum Power { RUNNING, STARTING, STOPPING, OFFLINE }

    private static final class Entry {
        final ServerFacts facts;
        ServerSnapshot snapshot;

        Entry(final ServerFacts facts, final ServerSnapshot snapshot) {
            this.facts = facts;
            this.snapshot = snapshot;
        }
    }

    private final Clock clock;
    private final Logger logger;
    private volatile Settings settings;
    private final Map<String, Entry> entries = new ConcurrentHashMap<>();
    private final List<Consumer<StateChange>> listeners = new CopyOnWriteArrayList<>();

    public ServerStates(final Settings settings, final Clock clock, final Logger logger) {
        this.settings = settings;
        this.clock = clock;
        this.logger = logger;
    }

    /** New timings; servers keep their facts. */
    public void settings(final Settings fresh) {
        this.settings = fresh;
        for (final Entry entry : this.entries.values()) {
            synchronized (entry) {
                entry.facts.settings(fresh.facts());
            }
        }
    }

    public Settings settings() {
        return this.settings;
    }

    /** Adds a listener; the returned action removes it. */
    public Runnable listen(final Consumer<StateChange> listener) {
        this.listeners.add(listener);
        return () -> this.listeners.remove(listener);
    }

    // ---- inputs ------------------------------------------------------------------------------

    public void ping(final String server, final Reachability result) {
        this.ping(server, result, 0);
    }

    /**
     * A ping result; {@code connected} is the number of players connected to that server through this proxy.
     */
    public void ping(final String server, final Reachability result, final int connected) {
        this.apply(server, facts -> facts.ping(result, connected));
    }

    public void restartScheduled(final String server, final String id, final int seconds) {
        this.countdownScheduled(server, id, false, seconds);
    }

    /** {@code countdown-scheduled}: a restart ({@code stop} false) or stop countdown. */
    public void countdownScheduled(final String server, final String id, final boolean stop, final int seconds) {
        final Instant eta = this.clock.instant().plusSeconds(seconds);
        this.apply(server, facts -> facts.countdownScheduled(id, stop, eta));
    }

    /** @return whether it cancelled the active countdown (a late cancel for an old one changes nothing) */
    public boolean restartCancelled(final String server, final String id) {
        final boolean[] cancelled = new boolean[1];
        this.apply(server, facts -> cancelled[0] = facts.restartCancelled(id));
        return cancelled[0];
    }

    public void countdownEnded(final String server, final String id) {
        final Instant now = this.clock.instant();
        this.apply(server, facts -> facts.countdownEnded(id, now));
    }

    public void stopping(final String server, final String source) {
        final Instant now = this.clock.instant();
        this.apply(server, facts -> facts.stopping(now, source));
    }

    public void pelican(final String server, final Power power) {
        final Instant now = this.clock.instant();
        final ServerFacts.Power mapped = ServerFacts.Power.valueOf(power.name());
        this.apply(server, facts -> facts.pelican(mapped, now));
    }

    /** The connection to the server broke (players lost it at once), or a kick text said it crashed. */
    public void crash(final String server) {
        final Instant now = this.clock.instant();
        this.apply(server, facts -> facts.crash(now));
    }

    /** A kick text said the server restarts (no bridge countdown known). */
    public void restartKick(final String server) {
        final Instant now = this.clock.instant();
        this.apply(server, facts -> facts.restartKick(now));
    }

    public void override(final String server, final String source, final ServerState state, final @Nullable String note, final int priority) {
        this.apply(server, facts -> facts.override(source, state, note, priority));
    }

    public void clearOverride(final String server, final String source) {
        this.apply(server, facts -> facts.clearOverride(source));
    }

    /** Runs the time-based rules for every server. */
    public void tick() {
        for (final String server : List.copyOf(this.entries.keySet())) {
            this.apply(server, facts -> { });
        }
    }

    /** Forgets servers that aren't in {@code keep} (after a reload). */
    public void retain(final java.util.Set<String> keep) {
        this.entries.keySet().removeIf(server -> !keep.contains(server));
    }

    // ---- reads -------------------------------------------------------------------------------

    public ServerSnapshot snapshot(final String server) {
        final Entry entry = this.entries.get(server);
        if (entry == null) {
            return unknown(server, this.clock.instant());
        }
        synchronized (entry) {
            return entry.snapshot;
        }
    }

    /** Every known server, sorted by name. */
    public List<ServerSnapshot> snapshots() {
        final Map<String, ServerSnapshot> sorted = new TreeMap<>();
        this.entries.keySet().forEach(server -> sorted.put(server, this.snapshot(server)));
        return new ArrayList<>(sorted.values());
    }

    /** Status warnings of a server (newest last). */
    public List<String> warnings(final String server) {
        final Entry entry = this.entries.get(server);
        if (entry == null) {
            return List.of();
        }
        synchronized (entry) {
            return entry.facts.warnings();
        }
    }

    /** The active bridge countdown of a server, if any. */
    public @Nullable String countdown(final String server) {
        final Entry entry = this.entries.get(server);
        if (entry == null) {
            return null;
        }
        synchronized (entry) {
            return entry.facts.countdownId();
        }
    }

    /**
     * The last real sign that the server was down (failed ping, lost connection, crash or restart kick, a stop
     * from the bridge or Pelican), or null. A countdown's end alone doesn't count.
     */
    public @Nullable Instant lastDown(final String server) {
        final Entry entry = this.entries.get(server);
        if (entry == null) {
            return null;
        }
        synchronized (entry) {
            return entry.facts.lastDown();
        }
    }

    /** Whether the server's active countdown is a stop (false when none runs or it is a restart). */
    public boolean countdownIsStop(final String server) {
        final Entry entry = this.entries.get(server);
        if (entry == null) {
            return false;
        }
        synchronized (entry) {
            return entry.facts.countdownIsStop();
        }
    }

    /** Whether the last announced restart of the server timed out (the return offer is dropped). */
    public boolean restartTimedOut(final String server) {
        final ServerSnapshot snapshot = this.snapshot(server);
        return "restart timed out".equals(snapshot.note());
    }

    // ---- internals ---------------------------------------------------------------------------

    private void apply(final String server, final Consumer<ServerFacts> input) {
        final Instant now = this.clock.instant();
        final Entry entry = this.entries.computeIfAbsent(server,
            name -> new Entry(new ServerFacts(name, this.settings.facts()), unknown(name, now)));
        final StateChange change;
        final List<String> warnings;
        synchronized (entry) {
            input.accept(entry.facts);
            final ServerFacts.Computed computed = entry.facts.compute(now);
            warnings = entry.facts.takeNewWarnings();
            final ServerSnapshot before = entry.snapshot;
            final boolean same = before.state() == computed.state() && Objects.equals(before.eta(), computed.eta())
                && Objects.equals(before.note(), computed.note()) && before.playerCause() == computed.playerCause();
            final ServerSnapshot after = new ServerSnapshot(server, computed.state(), computed.eta(), computed.note(), computed.playerCause(),
                computed.online(), computed.max(), computed.protocol(), computed.version(),
                before.state() == computed.state() ? before.changedAt() : now, computed.source());
            entry.snapshot = after;
            change = same ? null : new StateChange(before, after);
        }
        for (final String warning : warnings) {
            this.logger.warn("Server {}: {}", server, warning);
        }
        if (change != null) {
            this.publish(change);
        }
    }

    private void publish(final StateChange change) {
        final ServerSnapshot after = change.after();
        if (change.before().state() != after.state()) {
            this.logger.info("Server {} is now {}{}{}.", after.server(), after.state().name().toLowerCase(java.util.Locale.ROOT),
                after.note() == null ? "" : " (" + after.note() + ")",
                after.eta() == null ? "" : ", back in about " + Math.max(0, Duration.between(this.clock.instant(), after.eta()).toSeconds()) + " s");
        }
        for (final Consumer<StateChange> listener : this.listeners) {
            try {
                listener.accept(change);
            } catch (final RuntimeException e) {
                this.logger.error("A state listener failed", e);
            }
        }
    }

    private static ServerSnapshot unknown(final String server, final Instant now) {
        return new ServerSnapshot(server, ServerState.UNKNOWN, null, null, PlayerCause.NONE, 0, 0, -1, null, now, "ping");
    }
}
