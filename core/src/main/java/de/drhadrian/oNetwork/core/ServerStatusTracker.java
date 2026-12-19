package de.drhadrian.oNetwork.core;

import de.drhadrian.oNetwork.api.server.Reachability;
import org.slf4j.Logger;

import java.time.Clock;
import java.util.Collection;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;

/**
 * Pings the servers modules watch, in the background, and keeps the last result for each. Modules read
 * it on the login path without waiting. Thread-safe: results arrive on Velocity's network threads,
 * reads come from event and command threads.
 */
public final class ServerStatusTracker {

    /** Pings one server by its Velocity name; completes with its reachability, never exceptionally. */
    @FunctionalInterface
    public interface Pinger {
        CompletableFuture<Reachability> ping(String server);
    }

    private final Pinger pinger;
    private final Predicate<String> registered;
    private final Clock clock;
    private final Logger logger;
    private final Map<String, Reachability> states = new ConcurrentHashMap<>();
    private final Map<String, Set<String>> watches = new ConcurrentHashMap<>();
    private final Set<String> inFlight = ConcurrentHashMap.newKeySet();
    private volatile java.util.function.BiConsumer<String, Reachability> results = (server, result) -> { };

    /** Called with every ping result of a watched server (the server-state rules). */
    public void onResult(final java.util.function.BiConsumer<String, Reachability> listener) {
        this.results = listener;
    }

    public ServerStatusTracker(final Pinger pinger, final Predicate<String> registered, final Clock clock, final Logger logger) {
        this.pinger = pinger;
        this.registered = registered;
        this.clock = clock;
        this.logger = logger;
    }

    /** {@code owner} (a module id) watches {@code servers} too; new servers are pinged right away. */
    public void watch(final String owner, final Collection<String> servers) {
        final Set<String> mine = this.watches.computeIfAbsent(owner, o -> ConcurrentHashMap.newKeySet());
        for (final String server : servers) {
            if (mine.add(server) && !this.states.containsKey(server)) {
                this.ping(server);
            }
        }
    }

    /** {@code owner} watches nothing any more; servers nobody watches are forgotten. */
    public void unwatch(final String owner) {
        this.watches.remove(owner);
        final Set<String> watched = this.watched();
        this.states.keySet().removeIf(server -> !watched.contains(server));
    }

    /** Every watched server, sorted. */
    public Set<String> watched() {
        final Set<String> all = new TreeSet<>();
        this.watches.values().forEach(all::addAll);
        return all;
    }

    public Reachability of(final String server) {
        return this.states.getOrDefault(server, Reachability.unknown());
    }

    public boolean registered(final String server) {
        return this.registered.test(server);
    }

    /** Pings every watched server (the repeating task). A server still being pinged is skipped. */
    public void pingAll() {
        for (final String server : this.watched()) {
            this.ping(server);
        }
    }

    private void ping(final String server) {
        if (!this.inFlight.add(server)) {
            return;
        }
        final CompletableFuture<Reachability> result;
        try {
            result = this.registered.test(server)
                ? this.pinger.ping(server)
                : CompletableFuture.completedFuture(Reachability.down(this.clock.instant()));
        } catch (final RuntimeException e) {
            this.inFlight.remove(server);
            this.logger.warn("Pinging server {} failed: {}", server, e.toString());
            this.record(server, Reachability.down(this.clock.instant()));
            return;
        }
        result.whenComplete((reachability, error) -> {
            this.inFlight.remove(server);
            this.record(server, error == null && reachability != null ? reachability : Reachability.down(this.clock.instant()));
        });
    }

    private void record(final String server, final Reachability reachability) {
        // Only for servers still watched: an unwatch in the meantime must not bring the entry back.
        if (this.watched().contains(server)) {
            this.states.put(server, reachability);
            try {
                this.results.accept(server, reachability);
            } catch (final RuntimeException e) {
                this.logger.error("Handling the ping result of {} failed", server, e);
            }
        }
    }
}
