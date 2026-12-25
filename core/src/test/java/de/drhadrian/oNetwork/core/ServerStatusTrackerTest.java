package de.drhadrian.oNetwork.core;

import de.drhadrian.oNetwork.api.server.Reachability;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ServerStatusTrackerTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-18T12:00:00Z"), ZoneOffset.UTC);

    private final List<String> pinged = new ArrayList<>();
    private final List<CompletableFuture<Reachability>> open = new ArrayList<>();

    private ServerStatusTracker tracker(final Set<String> registered) {
        return new ServerStatusTracker(server -> {
            this.pinged.add(server);
            final CompletableFuture<Reachability> future = new CompletableFuture<>();
            this.open.add(future);
            return future;
        }, registered::contains, CLOCK, LoggerFactory.getLogger("test"));
    }

    @Test
    void watchedServersArePingedAtOnceAndTheResultIsKept() {
        final ServerStatusTracker tracker = this.tracker(Set.of("m4u"));
        assertEquals(Reachability.State.UNKNOWN, tracker.of("m4u").state());
        tracker.watch("join", List.of("m4u"));
        assertEquals(List.of("m4u"), this.pinged);
        this.open.getFirst().complete(Reachability.up(3, 150, CLOCK.instant()));
        assertEquals(new Reachability(Reachability.State.UP, 3, 150, CLOCK.instant()), tracker.of("m4u"));
    }

    @Test
    void aServerStillBeingPingedIsNotPingedAgain() {
        final ServerStatusTracker tracker = this.tracker(Set.of("m4u"));
        tracker.watch("join", List.of("m4u"));
        tracker.pingAll();
        tracker.pingAll();
        assertEquals(List.of("m4u"), this.pinged);
        this.open.getFirst().complete(Reachability.down(CLOCK.instant()));
        tracker.pingAll();
        assertEquals(List.of("m4u", "m4u"), this.pinged);
    }

    @Test
    void aFailedPingCountsAsDown() {
        final ServerStatusTracker tracker = this.tracker(Set.of("m4u"));
        tracker.watch("join", List.of("m4u"));
        this.open.getFirst().completeExceptionally(new RuntimeException("timeout"));
        assertEquals(Reachability.State.DOWN, tracker.of("m4u").state());
    }

    @Test
    void anUnregisteredServerIsDownWithoutAPing() {
        final ServerStatusTracker tracker = this.tracker(Set.of());
        tracker.watch("join", List.of("ghost"));
        assertEquals(List.of(), this.pinged);
        assertEquals(Reachability.State.DOWN, tracker.of("ghost").state());
        assertFalse(tracker.registered("ghost"));
    }

    @Test
    void serversNobodyWatchesAreForgotten() {
        final ServerStatusTracker tracker = this.tracker(Set.of("lobby"));
        tracker.watch("join", List.of("lobby"));
        tracker.watch("fallback", List.of("lobby"));
        this.open.getFirst().complete(Reachability.up(0, 0, CLOCK.instant()));
        tracker.unwatch("join");
        assertEquals(Reachability.State.UP, tracker.of("lobby").state(), "fallback still watches it");
        tracker.unwatch("fallback");
        assertEquals(Reachability.State.UNKNOWN, tracker.of("lobby").state());
        assertTrue(tracker.watched().isEmpty());
    }

    @Test
    void aResultArrivingAfterUnwatchIsDropped() {
        final ServerStatusTracker tracker = this.tracker(Set.of("lobby"));
        tracker.watch("join", List.of("lobby"));
        tracker.unwatch("join");
        this.open.getFirst().complete(Reachability.up(0, 0, CLOCK.instant()));
        assertEquals(Reachability.State.UNKNOWN, tracker.of("lobby").state());
    }

    @Test
    void fullMeansAtTheLimit() {
        assertTrue(Reachability.up(150, 150, CLOCK.instant()).full());
        assertFalse(Reachability.up(149, 150, CLOCK.instant()).full());
        assertFalse(Reachability.up(10, 0, CLOCK.instant()).full(), "no limit reported");
        assertFalse(Reachability.down(CLOCK.instant()).full());
    }
}
