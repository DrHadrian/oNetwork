package de.drhadrian.oNetwork.state;

import de.drhadrian.oNetwork.api.network.PlayerCause;
import de.drhadrian.oNetwork.api.network.ServerSnapshot;
import de.drhadrian.oNetwork.api.network.ServerState;
import de.drhadrian.oNetwork.api.network.StateChange;
import de.drhadrian.oNetwork.api.server.Reachability;
import de.drhadrian.oNetwork.testing.MutableClock;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The state rules of the plan review (C1), one by one. */
class ServerStatesTest {

    private final MutableClock clock = new MutableClock();
    private final ServerStates states = new ServerStates(ServerStates.Settings.DEFAULTS, this.clock, LoggerFactory.getLogger("test"));

    private void up() {
        this.states.ping("m4u", Reachability.up(10, 150, this.clock.instant()));
    }

    private void down() {
        this.states.ping("m4u", Reachability.down(this.clock.instant()));
    }

    private void later(final int seconds) {
        this.clock.advance(Duration.ofSeconds(seconds));
    }

    private ServerSnapshot now() {
        this.states.tick();
        return this.states.snapshot("m4u");
    }

    private ServerState state() {
        return this.now().state();
    }

    // ---- rule 7: pings alone -------------------------------------------------------------------

    @Test
    void pingsAloneGiveOnlineOfflineOrUnknown() {
        assertEquals(ServerState.UNKNOWN, this.state());
        this.up();
        assertEquals(ServerState.ONLINE, this.state());
        assertEquals(10, this.now().online());
        this.down();
        assertEquals(ServerState.OFFLINE, this.state());
    }

    // ---- F6: failed pings during a countdown ----------------------------------------------------

    private void downWith(final int connected) {
        this.states.ping("m4u", Reachability.down(this.clock.instant()), connected);
    }

    @Test
    void f6OneOrTwoFailedPingsDuringACountdownDontEndIt() {
        this.up();
        this.states.restartScheduled("m4u", "daily", 120);
        this.later(20);
        this.downWith(0);
        assertEquals(ServerState.RESTARTING, this.state());
        this.later(5);
        this.downWith(0);
        this.later(5);
        this.up();
        assertEquals(ServerState.RESTARTING, this.state(), "a lag spike is no restart");
        assertEquals(this.clock.instant().plusSeconds(90), this.now().eta());
        assertNull(this.states.lastDown("m4u"));
    }

    @Test
    void f6TwoFailedPingsDuringAStopCountdownKeepItStopping() {
        this.up();
        this.states.countdownScheduled("m4u", "s1", true, 120);
        this.later(20);
        this.downWith(0);
        this.later(5);
        this.downWith(0);
        this.later(5);
        this.up();
        assertEquals(ServerState.STOPPING, this.state());
        assertNull(this.states.lastDown("m4u"));
    }

    @Test
    void f6FailedPingsWhilePlayersAreConnectedDontEndIt() {
        this.up();
        this.states.restartScheduled("m4u", "daily", 120);
        for (int i = 0; i < 6; i++) {
            this.later(5);
            this.downWith(4);
        }
        this.later(5);
        this.up();
        assertEquals(ServerState.RESTARTING, this.state());
        assertNull(this.states.lastDown("m4u"), "players are still on it through the proxy");
    }

    @Test
    void f6ThreeFailedPingsInARowOnAnEmptyServerEndIt() {
        this.up();
        this.states.restartScheduled("m4u", "daily", 120);
        this.later(20);
        this.downWith(0);
        this.later(5);
        this.downWith(0);
        assertNull(this.states.lastDown("m4u"));
        this.later(5);
        this.downWith(0);
        assertEquals(this.clock.instant(), this.states.lastDown("m4u"));
        this.later(30);
        this.up();
        assertEquals(ServerState.ONLINE, this.state(), "it really went down and came back");
    }

    @Test
    void f6AGoodPingInBetweenStartsTheCountAgain() {
        this.up();
        this.states.restartScheduled("m4u", "daily", 120);
        this.later(10);
        this.downWith(0);
        this.later(5);
        this.downWith(0);
        this.later(5);
        this.up();
        this.later(5);
        this.downWith(0);
        this.later(5);
        this.downWith(0);
        assertNull(this.states.lastDown("m4u"), "two in a row since the good ping");
        this.later(5);
        this.downWith(0);
        assertEquals(this.clock.instant(), this.states.lastDown("m4u"));
    }

    @Test
    void f6AfterTheCountdownsEndOneFailedPingCountsAsBefore() {
        this.up();
        this.states.restartScheduled("m4u", "daily", 60);
        this.later(60);
        this.downWith(3);
        assertEquals(this.clock.instant(), this.states.lastDown("m4u"));
    }

    @Test
    void f6WithoutACountdownOneFailedPingCountsAsBefore() {
        this.up();
        this.later(5);
        this.downWith(2);
        assertEquals(this.clock.instant(), this.states.lastDown("m4u"));
        assertEquals(ServerState.OFFLINE, this.state());
    }

    @Test
    void f6ACrashOrStoppingStillCountsAtOnceDuringACountdown() {
        this.up();
        this.states.restartScheduled("m4u", "daily", 120);
        this.later(10);
        this.states.stopping("m4u", "bridge");
        assertEquals(this.clock.instant(), this.states.lastDown("m4u"));
    }

    @Test
    void f8AnUpdateOfTheSameCountdownDoesntStartTheCountAgain() {
        this.up();
        this.states.restartScheduled("m4u", "daily", 120);
        this.later(5);
        this.downWith(0);
        this.later(5);
        this.downWith(0);
        this.states.restartScheduled("m4u", "daily", 100);
        this.later(5);
        this.downWith(0);
        assertEquals(this.clock.instant(), this.states.lastDown("m4u"), "three in a row during one countdown");
    }

    // ---- rule 2: announced restarts --------------------------------------------------------------

    @Test
    void pingsDontEndACountdownEarly() {
        // B2: the countdown runs, the server still answers pings: it stays RESTARTING with its ETA.
        this.up();
        this.states.restartScheduled("m4u", "daily", 300);
        for (int i = 0; i < 10; i++) {
            this.later(5);
            this.up();
            assertEquals(ServerState.RESTARTING, this.state());
        }
        assertEquals(this.clock.instant().plusSeconds(250), this.now().eta());
        assertEquals(PlayerCause.RESTART, this.now().playerCause());
    }

    @Test
    void theFirstPingAfterTheServerWentDownEndsTheRestart() {
        this.up();
        this.states.restartScheduled("m4u", "daily", 60);
        this.later(60);
        this.down();
        assertEquals(ServerState.RESTARTING, this.state());
        this.later(3);
        this.up();
        assertEquals(ServerState.ONLINE, this.state(), "a ping that finished long enough after the down");
    }

    @Test
    void aPingFinishingRightAfterTheDownDoesntCount() {
        this.up();
        this.states.restartScheduled("m4u", "daily", 60);
        this.later(60);
        this.down();
        this.clock.advance(Duration.ofMillis(1000));
        this.up();
        assertEquals(ServerState.RESTARTING, this.state(), "it may have started before the server went down");
        this.later(5);
        this.up();
        assertEquals(ServerState.ONLINE, this.state());
    }

    @Test
    void theCountdownEndAloneNeedsTenSecondsBeforeAPingCounts() {
        this.up();
        this.states.restartScheduled("m4u", "daily", 30);
        this.later(30);
        this.states.countdownEnded("m4u", "daily");
        this.later(3);
        this.up();
        assertEquals(ServerState.RESTARTING, this.state(), "the server may still be shutting down");
        this.later(1);
        this.down();
        this.later(5);
        this.up();
        assertEquals(ServerState.ONLINE, this.state(), "after a real down, the normal settle time");
    }

    @Test
    void aCountdownWhoseServerNeverWentDownIsDroppedWithAWarning() {
        this.up();
        this.states.restartScheduled("m4u", "daily", 60);
        this.later(60 + 119);
        this.up();
        assertEquals(ServerState.RESTARTING, this.state());
        this.later(2);
        this.up();
        assertEquals(ServerState.ONLINE, this.state());
        assertTrue(this.states.warnings("m4u").getLast().contains("announced restart didn't happen"), this.states.warnings("m4u").toString());
    }

    @Test
    void aRestartThatTakesTooLongBecomesOfflineAndDropsTheReturn() {
        this.up();
        this.states.restartScheduled("m4u", "daily", 10);
        this.later(10);
        this.down();
        this.later(9 * 60);
        this.down();
        assertEquals(ServerState.RESTARTING, this.state());
        this.later(61);
        this.down();
        assertEquals(ServerState.OFFLINE, this.state());
        assertEquals("restart timed out", this.now().note());
        assertTrue(this.states.restartTimedOut("m4u"));
        assertTrue(this.states.warnings("m4u").getLast().contains("longer than 10 min"));
        this.later(5);
        this.up();
        assertEquals(ServerState.ONLINE, this.state());
        assertNull(this.now().note());
    }

    @Test
    void aCancelledCountdownGoesBackToThePingState() {
        this.up();
        this.states.restartScheduled("m4u", "daily", 60);
        assertTrue(this.states.restartCancelled("m4u", "daily"));
        assertEquals(ServerState.ONLINE, this.state());
    }

    @Test
    void aLateCancelForAnOldCountdownChangesNothing() {
        this.up();
        this.states.restartScheduled("m4u", "first", 60);
        this.states.restartScheduled("m4u", "second", 120);
        assertEquals("second", this.states.countdown("m4u"), "a new id replaces the countdown");
        assertEquals(false, this.states.restartCancelled("m4u", "first"));
        assertEquals(ServerState.RESTARTING, this.state());
        assertEquals(this.clock.instant().plusSeconds(120), this.now().eta());
    }

    @Test
    void theSameIdUpdatesTheTimeLeft() {
        this.states.restartScheduled("m4u", "daily", 300);
        this.later(100);
        this.states.restartScheduled("m4u", "daily", 150);
        assertEquals(this.clock.instant().plusSeconds(150), this.now().eta());
        assertEquals("daily", this.states.countdown("m4u"));
    }

    @Test
    void aCancelAfterTheServerWentDownChangesNothing() {
        this.up();
        this.states.restartScheduled("m4u", "daily", 10);
        this.later(10);
        this.down();
        assertEquals(false, this.states.restartCancelled("m4u", "daily"));
        assertEquals(ServerState.RESTARTING, this.state());
    }

    @Test
    void anAnnouncedStopIsStoppingWithEtaThenOfflineUntilStartedAgain() {
        this.up();
        this.states.countdownScheduled("m4u", "r-1", true, 60);
        assertEquals(ServerState.STOPPING, this.state());
        assertEquals(PlayerCause.STOP, this.now().playerCause());
        assertEquals(this.clock.instant().plusSeconds(60), this.now().eta());
        this.later(60);
        this.states.countdownEnded("m4u", "r-1");
        this.later(3);
        this.up();
        assertEquals(ServerState.STOPPING, this.state(), "still shutting down");
        this.down();
        assertEquals(ServerState.OFFLINE, this.state());
        this.later(20 * 60);
        this.down();
        assertEquals(ServerState.OFFLINE, this.state());
        assertTrue(this.states.warnings("m4u").isEmpty(), "a stop has no restart timeout");
        this.later(5);
        this.up();
        assertEquals(ServerState.ONLINE, this.state());
    }

    @Test
    void aStopThatDidntHappenIsDroppedWithAWarning() {
        this.up();
        this.states.countdownScheduled("m4u", "r-1", true, 10);
        this.later(10 + 121);
        this.up();
        assertEquals(ServerState.ONLINE, this.state());
        assertTrue(this.states.warnings("m4u").getLast().contains("announced stop didn't happen"));
    }

    // ---- rule 3: crash during a countdown ------------------------------------------------------

    @Test
    void aCrashDuringTheCountdownIsCrashedForStaffAndARestartForPlayers() {
        this.up();
        this.states.restartScheduled("m4u", "daily", 300);
        this.later(20);
        this.states.crash("m4u");
        final ServerSnapshot snapshot = this.now();
        assertEquals(ServerState.CRASHED, snapshot.state());
        assertEquals("during an announced restart", snapshot.note());
        assertEquals(PlayerCause.RESTART, snapshot.playerCause());
        assertNotNull(snapshot.eta());
        this.later(5);
        this.up();
        assertEquals(ServerState.ONLINE, this.state());
    }

    @Test
    void lostConnectionsAfterTheCountdownEndedAreNoCrash() {
        this.up();
        this.states.restartScheduled("m4u", "daily", 10);
        this.later(10);
        this.states.countdownEnded("m4u", "daily");
        this.states.crash("m4u");
        assertEquals(ServerState.RESTARTING, this.state());
    }

    // ---- rule 4: clean stop --------------------------------------------------------------------

    @Test
    void aCleanStopIsStoppingThenOfflineUntilAPingOrPelicanStarting() {
        this.up();
        this.states.stopping("m4u", "bridge");
        assertEquals(ServerState.STOPPING, this.state());
        assertEquals(PlayerCause.STOP, this.now().playerCause());
        this.later(2);
        this.down();
        assertEquals(ServerState.OFFLINE, this.state());
        this.later(30);
        this.states.pelican("m4u", ServerStates.Power.STARTING);
        assertEquals(ServerState.STARTING, this.state());
        this.later(20);
        this.up();
        assertEquals(ServerState.ONLINE, this.state());
    }

    @Test
    void aStopFromPelicanCountsToo() {
        this.up();
        this.states.pelican("m4u", ServerStates.Power.STOPPING);
        assertEquals(ServerState.STOPPING, this.state());
        this.states.pelican("m4u", ServerStates.Power.OFFLINE);
        this.down();
        assertEquals(ServerState.OFFLINE, this.state());
    }

    // ---- rule 5: incidents ---------------------------------------------------------------------

    @Test
    void aCrashIsCrashedThenStartingThenOnline() {
        this.up();
        this.states.crash("m4u");
        assertEquals(ServerState.CRASHED, this.state());
        assertEquals(PlayerCause.CRASH, this.now().playerCause());
        this.later(1);
        this.up();
        assertEquals(ServerState.CRASHED, this.state(), "within the settle time");
        this.later(10);
        this.states.pelican("m4u", ServerStates.Power.STARTING);
        this.down();
        assertEquals(ServerState.STARTING, this.state());
        this.later(10);
        this.up();
        assertEquals(ServerState.ONLINE, this.state());
    }

    @Test
    void aRestartKickIsARestartWithoutEta() {
        this.up();
        this.states.restartKick("m4u");
        assertEquals(ServerState.RESTARTING, this.state());
        assertNull(this.now().eta());
        this.later(5);
        this.up();
        assertEquals(ServerState.ONLINE, this.state());
    }

    // ---- rule 6: Pelican and pings -------------------------------------------------------------

    @Test
    void pelicanRunningWithFailingPingsIsStarting() {
        this.down();
        this.states.pelican("m4u", ServerStates.Power.RUNNING);
        assertEquals(ServerState.STARTING, this.state());
        this.later(31);
        assertEquals(ServerState.OFFLINE, this.state(), "an old Pelican answer doesn't count");
    }

    @Test
    void pelicanOfflineWithAnsweringPingsMeansTheMappingIsWrong() {
        this.up();
        this.states.pelican("m4u", ServerStates.Power.OFFLINE);
        this.later(1);
        this.up();
        assertEquals(ServerState.ONLINE, this.state(), "pings win");
        assertTrue(this.states.warnings("m4u").getLast().contains("Pelican mapping looks wrong"), this.states.warnings("m4u").toString());
    }

    // ---- rule 1: state sources -----------------------------------------------------------------

    @Test
    void aStateSourceWinsAndTheHigherPriorityFirst() {
        this.up();
        this.states.restartScheduled("m4u", "daily", 60);
        this.states.override("m4u", "maintenance", ServerState.MAINTENANCE, "updates", 10);
        assertEquals(ServerState.MAINTENANCE, this.state());
        this.states.override("m4u", "events", ServerState.OFFLINE, null, 20);
        assertEquals(ServerState.OFFLINE, this.state());
        this.states.clearOverride("m4u", "events");
        this.states.clearOverride("m4u", "maintenance");
        assertEquals(ServerState.RESTARTING, this.state());
    }

    // ---- listeners -----------------------------------------------------------------------------

    @Test
    void listenersHearEachChangeOnce() {
        final List<StateChange> changes = new ArrayList<>();
        final Runnable remove = this.states.listen(changes::add);
        this.up();
        this.up();
        this.states.restartScheduled("m4u", "daily", 60);
        this.later(1);
        this.up();
        assertEquals(List.of(ServerState.ONLINE, ServerState.RESTARTING), changes.stream().map(change -> change.after().state()).toList());
        remove.run();
        this.down();
        assertEquals(2, changes.size());
    }
}
