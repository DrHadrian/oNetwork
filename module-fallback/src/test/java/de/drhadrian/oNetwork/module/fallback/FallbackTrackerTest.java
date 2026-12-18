package de.drhadrian.oNetwork.module.fallback;

import de.drhadrian.oNetwork.api.service.FallbackService.Cause;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FallbackTrackerTest {

    private static final Instant START = Instant.parse("2026-12-18T12:00:00Z");
    private final AtomicReference<Instant> now = new AtomicReference<>(START);
    private final Clock clock = new Clock() {
        @Override
        public ZoneOffset getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(final java.time.ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return FallbackTrackerTest.this.now.get();
        }
    };
    private final UUID steve = UUID.randomUUID();

    private FallbackTracker.Pending pending(final String to) {
        return new FallbackTracker.Pending("m4u", to, Cause.RESTART, false, Set.of("m4u", to), this.now.get());
    }

    @Test
    void anArrivalCompletesTheMove() {
        final FallbackTracker tracker = new FallbackTracker(this.clock);
        tracker.startPending(this.steve, this.pending("lobby"));
        final Optional<FallbackTracker.Arrival> arrival = tracker.connectedTo(this.steve, "Steve", "lobby");
        assertTrue(arrival.isPresent());
        assertEquals("m4u", arrival.get().move().from());
        assertEquals(Optional.of(arrival.get().move()), tracker.movedAway(this.steve));
        assertEquals(List.of(arrival.get().move()), tracker.movedAway());
        assertTrue(tracker.pending(this.steve).isEmpty());
    }

    @Test
    void goingToAnotherServerEndsTheMove() {
        final FallbackTracker tracker = new FallbackTracker(this.clock);
        tracker.startPending(this.steve, this.pending("lobby"));
        tracker.connectedTo(this.steve, "Steve", "lobby");
        assertEquals(Optional.empty(), tracker.connectedTo(this.steve, "Steve", "m4u"));
        assertTrue(tracker.movedAway(this.steve).isEmpty(), "back home");
    }

    @Test
    void arrivingSomewhereElseDropsThePendingMove() {
        final FallbackTracker tracker = new FallbackTracker(this.clock);
        tracker.startPending(this.steve, this.pending("lobby"));
        assertEquals(Optional.empty(), tracker.connectedTo(this.steve, "Steve", "hub"));
        assertTrue(tracker.pending(this.steve).isEmpty());
        assertTrue(tracker.movedAway().isEmpty());
    }

    @Test
    void anOldPendingMoveExpires() {
        final FallbackTracker tracker = new FallbackTracker(this.clock);
        tracker.startPending(this.steve, this.pending("lobby"));
        this.now.set(START.plus(FallbackTracker.PENDING_TIMEOUT).plusSeconds(1));
        assertTrue(tracker.pending(this.steve).isEmpty());
    }

    @Test
    void leavingForgetsEverything() {
        final FallbackTracker tracker = new FallbackTracker(this.clock);
        tracker.startPending(this.steve, this.pending("lobby"));
        tracker.connectedTo(this.steve, "Steve", "lobby");
        assertTrue(tracker.hasConnected(this.steve));
        tracker.left(this.steve);
        assertTrue(tracker.movedAway().isEmpty());
        assertFalse(tracker.hasConnected(this.steve));
    }

    @Test
    void manyPlayersMovedAtOnceAreAllTracked() throws Exception {
        final FallbackTracker tracker = new FallbackTracker(this.clock);
        final ExecutorService pool = Executors.newFixedThreadPool(8);
        final List<Future<?>> futures = new java.util.ArrayList<>();
        for (int i = 0; i < 500; i++) {
            final UUID player = UUID.randomUUID();
            final int n = i;
            futures.add(pool.submit(() -> {
                tracker.countKick();
                tracker.startPending(player, this.pending("lobby"));
                tracker.connectedTo(player, "p" + n, "lobby");
                if (n % 2 == 0) {
                    tracker.left(player);
                }
                return null;
            }));
        }
        for (final Future<?> future : futures) {
            future.get(30, TimeUnit.SECONDS);
        }
        pool.shutdown();
        assertEquals(500, tracker.kicksHandled());
        assertEquals(250, tracker.movedAway().size());
    }
}
