package de.drhadrian.oNetwork.transfer;

import com.velocitypowered.api.network.ProtocolVersion;
import com.velocitypowered.api.proxy.Player;
import de.drhadrian.oNetwork.api.network.ServerState;
import de.drhadrian.oNetwork.api.server.Reachability;
import de.drhadrian.oNetwork.api.transfer.GateDecision;
import de.drhadrian.oNetwork.api.transfer.TransferCause;
import de.drhadrian.oNetwork.api.transfer.TransferEvent;
import de.drhadrian.oNetwork.api.transfer.TransferHandle;
import de.drhadrian.oNetwork.api.transfer.TransferProgress;
import de.drhadrian.oNetwork.api.transfer.TransferRequest;
import de.drhadrian.oNetwork.testing.TestCore;
import net.kyori.adventure.text.Component;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Waves, the adaptive rate, skips, gates, cancel and a target going down mid-transfer (C5, N1, C6). */
class TransferServiceTest {

    private TestCore core;

    @BeforeEach
    void setUp() {
        this.core = new TestCore(null);
        this.online("m4u", 0, 150);
        this.online("lobby", 0, 500);
        this.online("hub", 0, 500);
        this.core.groups("""
            groups:
              m4u:
                servers: [m4u]
                versions: [26.3]
            """);
    }

    private void online(final String server, final int players, final int max) {
        this.core.state(server, Reachability.up(players, max, this.core.clock.instant()));
    }

    private void offline(final String server) {
        this.core.state(server, Reachability.down(this.core.clock.instant()));
    }

    private List<UUID> players(final int count, final String server) {
        final List<UUID> ids = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            ids.add(this.core.players.add(server + "-" + i, server).getUniqueId());
        }
        return ids;
    }

    private TransferHandle move(final List<UUID> players, final String target, final TransferCause cause, final List<String> chain) {
        return this.core.transfers.move(new TransferRequest(players, target, cause, chain, null));
    }

    @Test
    void playersMoveInWavesOfTheRate() {
        final TransferHandle handle = this.move(this.players(50, "m4u"), "lobby", TransferCause.SEND, List.of());
        assertEquals(20, this.core.players.countOn("lobby"), "the first wave right away");
        this.core.transfers.tick();
        assertEquals(40, this.core.players.countOn("lobby"));
        this.core.transfers.tick();
        assertEquals(new TransferProgress(50, 50, 0, 0, 0, false, null), handle.progress());
        assertTrue(handle.completion().isDone());
    }

    @Test
    void theRateHalvesOnFailuresAndGrowsBackButNeverBelowOne() {
        final AdaptiveRate rate = new AdaptiveRate(20, true);
        rate.waveFinished(true);
        assertEquals(10, rate.perWave());
        rate.waveFinished(true);
        rate.waveFinished(true);
        rate.waveFinished(true);
        rate.waveFinished(true);
        rate.waveFinished(true);
        assertEquals(1, rate.perWave());
        rate.waveFinished(false);
        assertEquals(6, rate.perWave());
        for (int i = 0; i < 10; i++) {
            rate.waveFinished(false);
        }
        assertEquals(20, rate.perWave());
        final AdaptiveRate fixed = new AdaptiveRate(20, false);
        fixed.waveFinished(true);
        assertEquals(20, fixed.perWave());
    }

    @Test
    void failedConnectsSlowTheNextWave() {
        this.core.players.connector = (player, server) -> CompletableFuture.completedFuture(
            new PlayerDirectory.ConnectResult(PlayerDirectory.Kind.FAILED, Component.text("full")));
        final TransferHandle handle = this.move(this.players(40, "m4u"), "lobby", TransferCause.SEND, List.of());
        assertEquals(20, handle.progress().failed());
        assertEquals(10, this.core.transfers.rate().perWave());
        this.core.transfers.tick();
        assertEquals(30, handle.progress().failed());
    }

    @Test
    void playersWhoLeftOrAreAlreadyThereAreSkipped() {
        final List<UUID> ids = this.players(3, "m4u");
        ids.add(this.core.players.add("there", "lobby").getUniqueId());
        this.core.players.remove(this.core.players.player(ids.getFirst()).orElseThrow());
        final List<TransferEvent> events = new CopyOnWriteArrayList<>();
        this.core.transfers.listen(events::add);
        final TransferHandle handle = this.move(ids, "lobby", TransferCause.SEND, List.of());
        assertEquals(new TransferProgress(4, 2, 0, 2, 0, false, null), handle.progress());
        // Skips are known while the wave is planned; moves when their connects finish.
        assertEquals(List.of(TransferEvent.Outcome.SKIPPED, TransferEvent.Outcome.SKIPPED, TransferEvent.Outcome.MOVED, TransferEvent.Outcome.MOVED),
            events.stream().map(TransferEvent::outcome).toList());
    }

    @Test
    void aTargetGoingDownMidTransferStopsASend() {
        final TransferHandle handle = this.move(this.players(50, "m4u"), "lobby", TransferCause.SEND, List.of("hub"));
        this.offline("lobby");
        this.core.transfers.tick();
        final TransferProgress progress = handle.progress();
        assertEquals(20, progress.moved());
        assertEquals(30, progress.failed());
        assertEquals(30, this.core.players.countOn("m4u"), "the rest stay where they are");
        assertTrue(progress.note().contains("went down"));
    }

    @Test
    void aTargetGoingDownMidFallbackSendsTheRestToTheNextChainEntry() {
        final TransferHandle handle = this.move(this.players(50, "m4u"), "lobby", TransferCause.FALLBACK, List.of("hub"));
        this.offline("lobby");
        this.core.transfers.tick();
        this.core.transfers.tick();
        assertEquals(20, this.core.players.countOn("lobby"));
        assertEquals(30, this.core.players.countOn("hub"));
        assertEquals("hub", handle.target());
        assertEquals("lobby went down: the rest go to hub", handle.progress().note());
    }

    @Test
    void cancelStopsTheRemainingWaves() {
        final TransferHandle handle = this.move(this.players(50, "m4u"), "lobby", TransferCause.SEND, List.of());
        handle.cancel();
        this.core.transfers.tick();
        final TransferProgress progress = handle.progress();
        assertTrue(progress.cancelled());
        assertTrue(progress.done());
        assertEquals(20, progress.moved());
        assertEquals(30, progress.remaining());
        assertEquals(30, this.core.players.countOn("m4u"));
        assertTrue(handle.completion().isDone());
        assertFalse(this.core.transfers.active().contains(handle));
    }

    @Test
    void aFullTargetIsFilledOnlyToItsLimitAndTheRestWait() {
        this.online("hub", 495, 500);
        final TransferHandle handle = this.move(this.players(10, "m4u"), "hub", TransferCause.SEND, List.of());
        assertEquals(5, this.core.players.countOn("hub"));
        this.core.transfers.tick();
        assertEquals(5, handle.progress().remaining(), "they wait for room");
        this.core.clock.advance(Duration.ofSeconds(61));
        this.online("hub", 500, 500);
        this.core.transfers.tick();
        assertEquals(5, handle.progress().failed());
        assertEquals("target stayed full", handle.progress().note());
    }

    @Test
    void aPlayerOnAnotherVersionIsNotSentToAServerThatDoesntTakeIt() {
        final Player old = this.core.players.add("old", "lobby", ProtocolVersion.MINECRAFT_26_1);
        final TransferHandle handle = this.move(List.of(old.getUniqueId()), "m4u", TransferCause.SEND, List.of());
        assertEquals(1, handle.progress().failed());
        assertEquals("lobby", this.core.players.on(old));
    }

    @Test
    void gatesCanRefuseRedirectOrKeepAPlayerWaiting() {
        final List<UUID> ids = this.players(3, "m4u");
        this.core.transfers.gate((player, group, server, cause) -> switch (player.getUsername()) {
            case "m4u-0" -> new GateDecision.Deny(Component.text("maintenance"));
            case "m4u-1" -> new GateDecision.Redirect("hub");
            case "m4u-2" -> new GateDecision.Wait(null);
            default -> GateDecision.ALLOW;
        });
        final TransferHandle handle = this.move(ids, "lobby", TransferCause.QUEUE, List.of());
        assertEquals(new TransferProgress(3, 1, 1, 1, 0, false, null), handle.progress());
        assertEquals(1, this.core.players.countOn("hub"));
    }

    @Test
    void aFailingGateNeverLocksPlayersOut() {
        this.core.transfers.gate((player, group, server, cause) -> {
            throw new IllegalStateException("broken gate");
        });
        final TransferHandle handle = this.move(this.players(1, "m4u"), "lobby", TransferCause.SEND, List.of());
        assertEquals(1, handle.progress().moved());
    }

    @Test
    void aWithdrawnPlayerIsSkippedAndNeverMoved() {
        this.core.transfers.rate(new AdaptiveRate(1, false));
        final List<UUID> ids = this.players(3, "m4u");
        final TransferHandle handle = this.move(ids, "lobby", TransferCause.FALLBACK, List.of());
        assertTrue(this.core.transfers.withdraw(ids.get(2)));
        assertFalse(this.core.transfers.withdraw(ids.get(0)), "already moved");
        this.core.transfers.tick();
        this.core.transfers.tick();
        assertEquals(new TransferProgress(3, 2, 0, 1, 0, false, null), handle.progress());
        assertEquals("m4u", this.core.players.on(this.core.players.player(ids.get(2)).orElseThrow()));
    }

    @Test
    void anUnknownOrDownTargetFailsEveryone() {
        this.offline("hub");
        final TransferHandle handle = this.move(this.players(5, "m4u"), "nowhere", TransferCause.SEND, List.of());
        assertEquals(5, handle.progress().failed());
        assertEquals(ServerState.OFFLINE, this.core.network.state("hub").state());
        assertEquals(5, this.move(this.players(5, "lobby"), "hub", TransferCause.SEND, List.of()).progress().failed());
    }

    @Test
    void f3AllTransfersShareOneBudgetPerSecondAlsoSingleReturns() {
        // 100 players click "return" in the same second: one transfer each, but together at most 20 per second.
        final List<TransferHandle> returns = new ArrayList<>();
        for (final UUID player : this.players(100, "lobby")) {
            returns.add(this.move(List.of(player), "m4u", TransferCause.RETURN, List.of()));
        }
        assertEquals(20, this.core.players.connects.get("m4u").get(), "the first second's budget");
        this.core.transfers.tick();
        assertEquals(40, this.core.players.connects.get("m4u").get(), "the next second's budget, in request order");
        assertTrue(returns.get(39).completion().isDone());
        assertFalse(returns.get(40).completion().isDone());
        for (int second = 0; second < 3; second++) {
            this.core.transfers.tick();
        }
        assertEquals(100, this.core.players.countOn("m4u"));
    }

    @Test
    void f3ABigTransferAndNewOnesShareTheSameBudget() {
        this.move(this.players(30, "m4u"), "lobby", TransferCause.SEND, List.of());
        assertEquals(20, this.core.players.countOn("lobby"));
        final TransferHandle late = this.move(this.players(5, "hub"), "lobby", TransferCause.SEND, List.of());
        assertEquals(20, this.core.players.countOn("lobby"), "this second's budget is spent");
        this.core.transfers.tick();
        assertEquals(35, this.core.players.countOn("lobby"), "the 10 left of the first and the 5 new ones");
        assertTrue(late.completion().isDone());
    }

    @Test
    void oneHundredFiftyPlayersWithSlowConnectsOnManyThreads() throws Exception {
        final ExecutorService pool = Executors.newFixedThreadPool(16);
        this.core.players.connector = (player, server) -> CompletableFuture.supplyAsync(() -> {
            try {
                Thread.sleep(5);
            } catch (final InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return new PlayerDirectory.ConnectResult(PlayerDirectory.Kind.SUCCESS, null);
        }, pool);
        final TransferHandle handle = this.move(this.players(150, "m4u"), "lobby", TransferCause.FALLBACK, List.of());
        final List<Thread> tickers = new ArrayList<>();
        for (int t = 0; t < 4; t++) {
            tickers.add(Thread.ofPlatform().start(() -> {
                for (int i = 0; i < 20; i++) {
                    this.core.transfers.tick();
                    this.core.transfers.withdraw(UUID.randomUUID());
                }
            }));
        }
        for (final Thread ticker : tickers) {
            ticker.join();
        }
        while (!handle.progress().done()) {
            this.core.transfers.tick();
            Thread.sleep(5);
        }
        final TransferProgress done = handle.completion().get(10, TimeUnit.SECONDS);
        pool.shutdown();
        assertEquals(150, done.moved());
        assertEquals(150, this.core.players.countOn("lobby"));
        assertEquals(150, this.core.players.connects.get("lobby").get(), "nobody was connected twice");
    }
}
