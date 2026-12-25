package de.drhadrian.oNetwork.bridge;

import de.drhadrian.oNetwork.api.network.ServerState;
import de.drhadrian.oNetwork.api.server.Reachability;
import de.drhadrian.oNetwork.config.YamlFiles;
import de.drhadrian.oNetwork.config.YamlValues;
import de.drhadrian.oNetwork.core.ServerStatusTracker;
import de.drhadrian.oNetwork.network.Groups;
import de.drhadrian.oNetwork.network.NetworkImpl;
import de.drhadrian.oNetwork.network.Versions;
import de.drhadrian.oNetwork.pelican.PelicanClient;
import de.drhadrian.oNetwork.state.ServerStates;
import de.drhadrian.oNetwork.testing.MutableClock;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/** The proxy side of the bridge (B1, C2, N2) without Velocity. */
class BridgeServiceTest {

    private final MutableClock clock = new MutableClock();
    private final Logger logger = mock(Logger.class);
    private final Set<String> registered = Set.of("m4u", "lobby");
    private final Set<String> reachable = ConcurrentHashMap.newKeySet();
    /** What was sent: server → messages (decoded). */
    private final Map<String, List<BridgeMessage>> sent = new ConcurrentHashMap<>();
    private final Set<String> mapped = ConcurrentHashMap.newKeySet();
    /** Pelican calls made: "server signal". */
    private final List<String> powered = new CopyOnWriteArrayList<>();
    /** Reports to the staff member. */
    private final List<BridgeService.Report> reports = new CopyOnWriteArrayList<>();
    private ServerStates states;
    private NetworkImpl network;
    private BridgeService service;

    @BeforeEach
    void setUp() {
        this.states = new ServerStates(ServerStates.Settings.DEFAULTS, this.clock, this.logger);
        this.network = new NetworkImpl(this.states, this.registered::contains, this.logger);
        this.network.groups(Groups.read(new YamlValues("config.yml", YamlFiles.values("""
            groups:
              smp:
                display-name: M4U
                servers: [m4u]
              lobby:
                role: hub
                display-name: Lobby
                servers: [lobby]
            """)).section("groups"), this.registered, Versions::protocol));
        this.service = this.service(BridgeSigner.of(BridgeSignerTest.SECRET));
        this.network.listenStates(this.service::stateChanged);
        this.states.ping("m4u", Reachability.up(10, 150, this.clock.instant()));
        this.states.ping("lobby", Reachability.up(2, 100, this.clock.instant()));
    }

    private BridgeService service(final BridgeSigner signer) {
        return new BridgeService(this.network, this.registered::contains, (server, data) -> {
            if (!this.reachable.contains(server)) {
                return false;
            }
            final BridgeCodec.Decoded decoded = BridgeCodec.decode(data);
            this.sent.computeIfAbsent(server, s -> new CopyOnWriteArrayList<>()).add(((BridgeCodec.Decoded.Ok) decoded).message());
            return true;
        }, signer, new BridgeService.Power() {
            @Override
            public boolean canPower(final String server) {
                return BridgeServiceTest.this.mapped.contains(server);
            }

            @Override
            public CompletableFuture<PelicanClient.PowerResult> power(final String server, final PelicanClient.Signal signal) {
                BridgeServiceTest.this.powered.add(server + " " + signal.name().toLowerCase(java.util.Locale.ROOT));
                return CompletableFuture.completedFuture(new PelicanClient.PowerResult(true, "accepted"));
            }
        }, this.clock, this.logger);
    }

    private void from(final String server, final String json) {
        this.service.fromServer(server, json.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void playerMessagesAreDroppedAndLoggedAtMostOncePerMinute() {
        final UUID steve = UUID.randomUUID();
        for (int i = 0; i < 50; i++) {
            this.service.fromPlayer(steve, "Steve");
        }
        verify(this.logger, times(1)).warn(anyString(), any(Object.class), any(Object.class));
        this.clock.advance(Duration.ofSeconds(61));
        this.service.fromPlayer(steve, "Steve");
        verify(this.logger, times(2)).warn(anyString(), any(Object.class), any(Object.class));
        assertEquals(51, this.service.playerMessagesDropped());
        assertEquals(ServerState.ONLINE, this.network.state("m4u").state(), "a player can't change any state");
    }

    @Test
    void backendMessagesDriveTheStatesOfTheirOwnServerOnly() {
        this.from("m4u", "{\"v\":2,\"type\":\"countdown-scheduled\",\"id\":\"daily\",\"action\":\"restart\",\"seconds\":300}");
        assertEquals(ServerState.RESTARTING, this.network.state("m4u").state());
        assertEquals(ServerState.ONLINE, this.network.state("lobby").state());
        this.from("m4u", "{\"v\":2,\"type\":\"countdown-cancelled\",\"id\":\"daily\"}");
        assertEquals(ServerState.ONLINE, this.network.state("m4u").state());
        this.from("ghost", "{\"v\":2,\"type\":\"stopping\"}");
        assertTrue(this.service.status().stream().noneMatch(status -> status.server().equals("ghost")), "unregistered servers are ignored");
    }

    @Test
    void theHelloNameIsOnlyAWarning() {
        this.from("m4u", "{\"v\":2,\"type\":\"hello\",\"bridge\":\"1.0.0\",\"server\":\"lobby\",\"requests\":true}");
        final BridgeService.Status status = this.service.status().getFirst();
        assertEquals("1.0.0", status.bridgeVersion());
        assertNotNull(status.nameWarning());
        assertEquals(ServerState.ONLINE, this.network.state("lobby").state());
        this.from("m4u", "{\"v\":2,\"type\":\"hello\",\"bridge\":\"1.0.0\",\"server\":\"m4u\",\"requests\":true}");
        assertNull(this.service.status().getFirst().nameWarning());
    }

    @Test
    void atMostThirtyMessagesPerTenSecondsPerServer() {
        for (int i = 0; i < 40; i++) {
            this.from("m4u", "{\"v\":2,\"type\":\"subscribe-states\"}");
        }
        BridgeService.Status status = this.service.status().getFirst();
        assertEquals(30, status.accepted());
        assertEquals(10, status.rateLimited());
        for (int i = 0; i < 5; i++) {
            this.from("lobby", "{\"v\":2,\"type\":\"subscribe-states\"}");
        }
        assertEquals(5, this.service.status().get(0).accepted(), "lobby has its own limit");
        this.clock.advance(Duration.ofSeconds(10));
        this.from("m4u", "{\"v\":2,\"type\":\"subscribe-states\"}");
        status = this.service.status().get(1);
        assertEquals(31, status.accepted());
    }

    @Test
    void badMessagesAreCountedAndAnUnknownVersionLoggedOnce() {
        this.from("m4u", "not json");
        this.from("m4u", "{\"v\":2,\"type\":\"launch-rockets\"}");
        this.from("m4u", "{\"v\":2,\"type\":\"countdown-scheduled\",\"id\":\"x\",\"action\":\"restart\",\"seconds\":0}");
        this.from("m4u", "{\"v\":2,\"type\":\"cancel-request\",\"server\":\"m4u\",\"id\":\"c\",\"countdown\":\"r\",\"ts\":1,\"sig\":\"AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA\"}");
        this.service.fromServer("m4u", new byte[5000]);
        for (int i = 0; i < 3; i++) {
            this.from("m4u", "{\"v\":7,\"type\":\"stopping\"}");
        }
        final BridgeService.Status status = this.service.status().getFirst();
        assertEquals(1, status.dropped().get(BridgeCodec.Problem.NOT_JSON));
        assertEquals(1, status.dropped().get(BridgeCodec.Problem.UNKNOWN_TYPE));
        assertEquals(2, status.dropped().get(BridgeCodec.Problem.INVALID), "out of range, and a proxy message sent by a backend");
        assertEquals(1, status.dropped().get(BridgeCodec.Problem.TOO_BIG));
        assertEquals(3, status.dropped().get(BridgeCodec.Problem.UNKNOWN_VERSION));
        assertEquals(8, status.droppedTotal());
        verify(this.logger, times(1)).warn(anyString(), any(), any(), any());
        assertEquals(ServerState.ONLINE, this.network.state("m4u").state());
    }

    @Test
    void statesGoOnlyToSubscribersAtMostOncePerSecond() {
        this.reachable.addAll(Set.of("m4u", "lobby"));
        this.service.tick();
        assertTrue(this.sent.isEmpty(), "nobody subscribed");
        this.from("lobby", "{\"v\":2,\"type\":\"subscribe-states\"}");
        this.service.tick();
        assertEquals(1, this.sent.get("lobby").size());
        assertNull(this.sent.get("m4u"));
        final BridgeMessage.States first = (BridgeMessage.States) this.sent.get("lobby").getFirst();
        assertEquals(List.of("smp", "lobby"), first.groups().stream().map(BridgeMessage.GroupState::name).toList());
        assertEquals("M4U", first.groups().getFirst().display());
        assertEquals("ONLINE", first.groups().getFirst().state());
        // Changes within the same second wait for the next second.
        this.from("m4u", "{\"v\":2,\"type\":\"countdown-scheduled\",\"id\":\"daily\",\"action\":\"restart\",\"seconds\":60}");
        this.service.tick();
        assertEquals(1, this.sent.get("lobby").size());
        this.clock.advance(Duration.ofSeconds(1));
        this.service.tick();
        assertEquals(2, this.sent.get("lobby").size());
        final BridgeMessage.States second = (BridgeMessage.States) this.sent.get("lobby").getLast();
        assertEquals("RESTARTING", second.groups().getFirst().state());
        assertEquals(this.clock.instant().plusSeconds(59).getEpochSecond(), second.groups().getFirst().eta());
        // Nothing changed: only a refresh every 15 s.
        this.clock.advance(Duration.ofSeconds(5));
        this.service.tick();
        assertEquals(2, this.sent.get("lobby").size());
        this.clock.advance(Duration.ofSeconds(10));
        this.service.tick();
        assertEquals(3, this.sent.get("lobby").size());
    }

    @Test
    void aSubscriptionEndsWhenTheServerGoesDown() {
        this.from("lobby", "{\"v\":2,\"type\":\"subscribe-states\"}");
        assertTrue(this.service.subscribed("lobby"));
        this.states.ping("lobby", Reachability.down(this.clock.instant()));
        assertFalse(this.service.subscribed("lobby"));
        this.from("lobby", "{\"v\":2,\"type\":\"subscribe-states\"}");
        this.from("lobby", "{\"v\":2,\"type\":\"stopping\"}");
        assertFalse(this.service.subscribed("lobby"));
    }

    private List<BridgeService.Kind> request(final BridgeMessage.Action action, final String... servers) {
        return this.service.requestCountdown(List.of(servers), action, 120, "update", "Adrian", this.reports::add).stream()
            .map(BridgeService.Report::kind).toList();
    }

    private BridgeMessage.CountdownRequest sentRequest(final String server) {
        return (BridgeMessage.CountdownRequest) this.sent.get(server).stream().filter(BridgeMessage.CountdownRequest.class::isInstance)
            .reduce((first, second) -> second).orElseThrow();
    }

    private List<BridgeService.Kind> reported() {
        return this.reports.stream().map(BridgeService.Report::kind).toList();
    }

    @Test
    void aCountdownRequestIsSignedForItsServerAndPelicanIsCalledOnceAtTheEnd() {
        this.mapped.add("m4u");
        this.reachable.add("m4u");
        assertEquals(List.of(BridgeService.Kind.SENT), this.request(BridgeMessage.Action.RESTART, "m4u"));
        final BridgeMessage.CountdownRequest request = this.sentRequest("m4u");
        assertEquals("m4u", request.server());
        assertEquals(this.clock.instant().getEpochSecond(), request.ts());
        assertTrue(BridgeSigner.of(BridgeSignerTest.SECRET).verify(request));
        this.from("m4u", "{\"v\":2,\"type\":\"countdown-scheduled\",\"id\":\"" + request.id() + "\",\"action\":\"restart\",\"seconds\":120}");
        assertEquals(List.of(BridgeService.Kind.SCHEDULED), this.reported());
        assertEquals(ServerState.RESTARTING, this.network.state("m4u").state());
        this.from("m4u", "{\"v\":2,\"type\":\"countdown-ended\",\"id\":\"" + request.id() + "\"}");
        this.clock.advance(Duration.ofSeconds(200));
        this.service.tick();
        assertEquals(List.of("m4u restart"), this.powered, "once, though the ETA passed too");
        assertEquals(List.of(BridgeService.Kind.SCHEDULED, BridgeService.Kind.POWER_OK), this.reported());
    }

    @Test
    void theEtaEndsTheCountdownWhenNobodyIsLeftToSayCountdownEnded() {
        this.mapped.add("m4u");
        this.reachable.add("m4u");
        this.request(BridgeMessage.Action.STOP, "m4u");
        final String id = this.sentRequest("m4u").id();
        this.from("m4u", "{\"v\":2,\"type\":\"countdown-scheduled\",\"id\":\"" + id + "\",\"action\":\"stop\",\"seconds\":120}");
        assertEquals(ServerState.STOPPING, this.network.state("m4u").state());
        this.clock.advance(Duration.ofSeconds(119));
        this.service.tick();
        assertTrue(this.powered.isEmpty());
        this.clock.advance(Duration.ofSeconds(1));
        this.service.tick();
        assertEquals(List.of("m4u stop"), this.powered);
    }

    @Test
    void nobodyOnTheServerMeansPelicanNow() {
        this.mapped.add("m4u");
        assertEquals(List.of(BridgeService.Kind.PELICAN_NOW), this.request(BridgeMessage.Action.RESTART, "m4u"));
        assertEquals(List.of("m4u restart"), this.powered);
    }

    @Test
    void requestsThatCantEndInPelicanOrCantBeSignedAreRefusedUpFront() {
        this.reachable.add("lobby");
        assertEquals(List.of(BridgeService.Kind.NOT_MAPPED), this.request(BridgeMessage.Action.RESTART, "lobby"));
        this.mapped.add("lobby");
        this.from("lobby", "{\"v\":2,\"type\":\"hello\",\"bridge\":\"1.0.0\",\"requests\":false,\"why\":\"no-secret\"}");
        final List<BridgeService.Report> answer = this.service.requestCountdown(List.of("lobby"), BridgeMessage.Action.RESTART, 60, null, "Adrian",
            this.reports::add);
        assertEquals(new BridgeService.Report("lobby", BridgeService.Kind.BRIDGE_OFF, "no-secret"), answer.getFirst());
        this.service = this.service(null);
        this.mapped.add("m4u");
        this.reachable.add("m4u");
        assertEquals(List.of(BridgeService.Kind.NO_SECRET), this.request(BridgeMessage.Action.RESTART, "m4u"));
        assertTrue(this.powered.isEmpty());
        assertTrue(this.sent.getOrDefault("m4u", List.of()).isEmpty());
    }

    @Test
    void aCancelledCountdownNeverCallsPelican() {
        this.mapped.add("m4u");
        this.reachable.add("m4u");
        this.request(BridgeMessage.Action.RESTART, "m4u");
        final String id = this.sentRequest("m4u").id();
        this.from("m4u", "{\"v\":2,\"type\":\"countdown-scheduled\",\"id\":\"" + id + "\",\"action\":\"restart\",\"seconds\":120}");
        final List<BridgeService.Report> cancel = this.service.requestCancel(List.of("m4u"), BridgeMessage.Action.RESTART, "Adrian", this.reports::add);
        assertEquals(BridgeService.Kind.CANCEL_SENT, cancel.getFirst().kind());
        final BridgeMessage.CancelRequest request = (BridgeMessage.CancelRequest) this.sent.get("m4u").getLast();
        assertEquals(id, request.countdown());
        assertTrue(BridgeSigner.of(BridgeSignerTest.SECRET).verify(request));
        this.from("m4u", "{\"v\":2,\"type\":\"countdown-cancelled\",\"id\":\"" + id + "\"}");
        this.from("m4u", "{\"v\":2,\"type\":\"countdown-ended\",\"id\":\"" + id + "\"}");
        this.clock.advance(Duration.ofSeconds(200));
        this.service.tick();
        assertTrue(this.powered.isEmpty());
        assertEquals(ServerState.ONLINE, this.network.state("m4u").state());
    }

    @Test
    void aCancelNobodyCouldHearIsRepeatedWhenTheBridgeSpeaksAgain() {
        this.mapped.add("m4u");
        this.reachable.add("m4u");
        this.request(BridgeMessage.Action.RESTART, "m4u");
        final String id = this.sentRequest("m4u").id();
        this.from("m4u", "{\"v\":2,\"type\":\"countdown-scheduled\",\"id\":\"" + id + "\",\"action\":\"restart\",\"seconds\":300}");
        this.reachable.remove("m4u");
        assertEquals(BridgeService.Kind.CANCELLED_HERE, this.service.requestCancel(List.of("m4u"), BridgeMessage.Action.RESTART, "Adrian", this.reports::add).getFirst().kind());
        this.reachable.add("m4u");
        this.from("m4u", "{\"v\":2,\"type\":\"countdown-scheduled\",\"id\":\"" + id + "\",\"action\":\"restart\",\"seconds\":200}");
        assertTrue(this.sent.get("m4u").getLast() instanceof final BridgeMessage.CancelRequest again && again.countdown().equals(id));
        this.clock.advance(Duration.ofSeconds(300));
        this.service.tick();
        assertTrue(this.powered.isEmpty());
    }

    @Test
    void aRejectedRequestOrNoAnswerIsReportedAndNothingIsCalled() {
        this.mapped.addAll(Set.of("m4u", "lobby"));
        this.reachable.addAll(Set.of("m4u", "lobby"));
        this.request(BridgeMessage.Action.RESTART, "m4u", "lobby");
        this.from("m4u", "{\"v\":2,\"type\":\"request-rejected\",\"id\":\"" + this.sentRequest("m4u").id() + "\",\"why\":\"expired\"}");
        assertEquals(new BridgeService.Report("m4u", BridgeService.Kind.REJECTED, "expired"), this.reports.getFirst());
        this.clock.advance(Duration.ofSeconds(11));
        this.service.tick();
        assertEquals(new BridgeService.Report("lobby", BridgeService.Kind.NO_ANSWER, null), this.reports.getLast());
        this.clock.advance(Duration.ofSeconds(300));
        this.service.tick();
        assertTrue(this.powered.isEmpty());
    }

    @Test
    void aCountdownReplacedByAnotherIsNotCalled() {
        this.mapped.add("m4u");
        this.reachable.add("m4u");
        this.request(BridgeMessage.Action.RESTART, "m4u");
        final String id = this.sentRequest("m4u").id();
        this.from("m4u", "{\"v\":2,\"type\":\"countdown-scheduled\",\"id\":\"" + id + "\",\"action\":\"restart\",\"seconds\":60}");
        this.from("m4u", "{\"v\":2,\"type\":\"countdown-scheduled\",\"id\":\"local-1\",\"action\":\"restart\",\"seconds\":600}");
        assertEquals(BridgeService.Kind.REPLACED, this.reports.getLast().kind());
        this.clock.advance(Duration.ofSeconds(700));
        this.service.tick();
        assertTrue(this.powered.isEmpty(), "a countdown the bridge started itself is never ours to end");
    }

    /** A restart countdown of ours that the bridge confirmed, ending in 120 s; returns its id. */
    private String armedRestart() {
        this.mapped.add("m4u");
        this.reachable.add("m4u");
        this.request(BridgeMessage.Action.RESTART, "m4u");
        final String id = this.sentRequest("m4u").id();
        this.from("m4u", "{\"v\":2,\"type\":\"countdown-scheduled\",\"id\":\"" + id + "\",\"action\":\"restart\",\"seconds\":120}");
        return id;
    }

    private void pastTheEnd() {
        this.clock.advance(Duration.ofSeconds(200));
        this.service.tick();
    }

    // ---- F1: a countdown is over once its server was really seen down -------------------------

    @Test
    void f1ACrashInTheMiddleEndsTheCountdownAndStaffAreTold() {
        this.armedRestart();
        this.clock.advance(Duration.ofSeconds(30));
        this.states.crash("m4u");
        this.service.tick();
        assertEquals(BridgeService.Kind.OVER, this.reports.getLast().kind());
        this.clock.advance(Duration.ofSeconds(20));
        this.states.ping("m4u", Reachability.up(5, 150, this.clock.instant()));
        this.pastTheEnd();
        assertTrue(this.powered.isEmpty(), "the server is back with players: no second restart at the old end time");
    }

    @Test
    void f1AStopInThePanelEndsTheCountdown() {
        this.armedRestart();
        this.clock.advance(Duration.ofSeconds(30));
        this.states.pelican("m4u", ServerStates.Power.STOPPING);
        this.states.ping("m4u", Reachability.down(this.clock.instant()));
        this.pastTheEnd();
        assertTrue(this.powered.isEmpty(), "a server staff stopped by hand must not be restarted (= started) again");
        assertTrue(this.reported().contains(BridgeService.Kind.OVER));
    }

    @Test
    void f1ARestartOnItsOwnEndsTheCountdown() {
        this.armedRestart();
        // F6: during the countdown, failed pings count after three in a row with nobody connected.
        for (int i = 0; i < 3; i++) {
            this.clock.advance(Duration.ofSeconds(10));
            this.states.ping("m4u", Reachability.down(this.clock.instant()), 0);
        }
        this.clock.advance(Duration.ofSeconds(30));
        this.states.ping("m4u", Reachability.up(0, 150, this.clock.instant()));
        this.pastTheEnd();
        assertTrue(this.powered.isEmpty());
    }

    @Test
    void f1AnotherPowerActionEndsTheCountdown() {
        this.armedRestart();
        // Everybody left, and staff restart again: nobody online, so that one goes to Pelican at once.
        this.reachable.remove("m4u");
        assertEquals(List.of(BridgeService.Kind.PELICAN_NOW), this.request(BridgeMessage.Action.RESTART, "m4u"));
        assertTrue(this.reported().contains(BridgeService.Kind.SUPERSEDED));
        this.pastTheEnd();
        assertEquals(List.of("m4u restart"), this.powered, "only the second request's call");
    }

    @Test
    void f1AStartFromStaffEndsTheCountdown() {
        this.armedRestart();
        this.service.powerSent("m4u", "Adrian");
        assertEquals(BridgeService.Kind.SUPERSEDED, this.reports.getLast().kind());
        this.pastTheEnd();
        assertTrue(this.powered.isEmpty());
    }

    @Test
    void f1TheNormalEndStillCallsPelicanOnceAtTheEndTime() {
        this.armedRestart();
        // The early move leaves nobody on the server; the bridge's countdown-ended can't come.
        this.reachable.remove("m4u");
        this.clock.advance(Duration.ofSeconds(119));
        this.service.tick();
        assertTrue(this.powered.isEmpty());
        this.clock.advance(Duration.ofSeconds(1));
        this.service.tick();
        assertEquals(List.of("m4u restart"), this.powered);
        // Pelican restarts it: it goes down after the end, which changes nothing.
        this.states.ping("m4u", Reachability.down(this.clock.instant()));
        this.pastTheEnd();
        assertEquals(List.of("m4u restart"), this.powered);
        assertFalse(this.reported().contains(BridgeService.Kind.OVER));
    }

    // ---- F6: slow pings don't end a countdown --------------------------------------------------

    @Test
    void f6OneOrTwoSlowPingsDontEndTheCountdownAndPelicanIsCalledOnceAtTheEnd() {
        this.armedRestart();
        this.clock.advance(Duration.ofSeconds(30));
        this.states.ping("m4u", Reachability.down(this.clock.instant()), 0);
        this.service.tick();
        this.clock.advance(Duration.ofSeconds(5));
        this.states.ping("m4u", Reachability.down(this.clock.instant()), 0);
        this.service.tick();
        this.clock.advance(Duration.ofSeconds(5));
        this.states.ping("m4u", Reachability.up(10, 150, this.clock.instant()), 10);
        this.service.tick();
        assertFalse(this.reported().contains(BridgeService.Kind.OVER));
        assertEquals(ServerState.RESTARTING, this.network.state("m4u").state());
        this.reachable.remove("m4u");
        this.clock.advance(Duration.ofSeconds(80));
        this.service.tick();
        assertEquals(List.of("m4u restart"), this.powered);
        this.pastTheEnd();
        assertEquals(List.of("m4u restart"), this.powered, "exactly once");
    }

    @Test
    void f6FailedPingsWithPlayersStillConnectedDontEndIt() {
        this.armedRestart();
        for (int i = 0; i < 5; i++) {
            this.clock.advance(Duration.ofSeconds(5));
            this.states.ping("m4u", Reachability.down(this.clock.instant()), 7);
            this.service.tick();
        }
        assertFalse(this.reported().contains(BridgeService.Kind.OVER));
        this.reachable.remove("m4u");
        this.pastTheEnd();
        assertEquals(List.of("m4u restart"), this.powered);
    }

    @Test
    void f6ThreeFailedPingsInARowOnAnEmptyServerEndItAndStaffAreTold() {
        this.armedRestart();
        for (int i = 0; i < 3; i++) {
            this.clock.advance(Duration.ofSeconds(5));
            this.states.ping("m4u", Reachability.down(this.clock.instant()), 0);
            this.service.tick();
        }
        assertEquals(BridgeService.Kind.OVER, this.reports.getLast().kind());
        this.pastTheEnd();
        assertTrue(this.powered.isEmpty());
    }

    @Test
    void f7FailedPingsWithPlayersConnectedDontCountOnceTheServerIsEmpty() {
        this.armedRestart();
        this.clock.advance(Duration.ofSeconds(90));
        // The server hangs with players on it: four failed pings in a row.
        for (int i = 0; i < 4; i++) {
            this.clock.advance(Duration.ofSeconds(5));
            this.states.ping("m4u", Reachability.down(this.clock.instant()), 7);
            this.service.tick();
            assertEquals(ServerState.RESTARTING, this.network.state("m4u").state());
        }
        // The early move empties it; the next failed ping is only the first one that counts.
        this.reachable.remove("m4u");
        this.clock.advance(Duration.ofSeconds(5));
        this.states.ping("m4u", Reachability.down(this.clock.instant()), 0);
        this.service.tick();
        assertEquals(ServerState.RESTARTING, this.network.state("m4u").state());
        assertFalse(this.reported().contains(BridgeService.Kind.OVER));
        assertTrue(this.powered.isEmpty(), "5 s before the end");
        this.clock.advance(Duration.ofSeconds(5));
        assertEquals(ServerState.RESTARTING, this.network.state("m4u").state());
        this.service.tick();
        assertEquals(List.of("m4u restart"), this.powered);
        this.pastTheEnd();
        assertEquals(List.of("m4u restart"), this.powered, "exactly once");
    }

    @Test
    void f8FailedPingsFromBeforeTheCountdownDontCount() {
        // The server already hangs with players on it when staff start a short countdown.
        for (int i = 0; i < 3; i++) {
            this.clock.advance(Duration.ofSeconds(5));
            this.states.ping("m4u", Reachability.down(this.clock.instant()), 7);
        }
        this.clock.advance(Duration.ofSeconds(1));
        this.mapped.add("m4u");
        this.reachable.add("m4u");
        this.request(BridgeMessage.Action.RESTART, "m4u");
        final String id = this.sentRequest("m4u").id();
        this.from("m4u", "{\"v\":2,\"type\":\"countdown-scheduled\",\"id\":\"" + id + "\",\"action\":\"restart\",\"seconds\":10}");
        // The early move empties it before the next ping, which fails too.
        this.reachable.remove("m4u");
        this.clock.advance(Duration.ofSeconds(4));
        this.states.ping("m4u", Reachability.down(this.clock.instant()), 0);
        this.service.tick();
        assertFalse(this.reported().contains(BridgeService.Kind.OVER));
        assertEquals(ServerState.RESTARTING, this.network.state("m4u").state());
        assertTrue(this.powered.isEmpty(), "6 s before the end");
        this.clock.advance(Duration.ofSeconds(6));
        this.service.tick();
        assertEquals(List.of("m4u restart"), this.powered);
        this.pastTheEnd();
        assertEquals(List.of("m4u restart"), this.powered, "exactly once");
    }

    // ---- F9: a failed ping before the bridge's answer doesn't end the countdown -----------------

    /** Staff ask for a restart of m4u; returns the countdown's id. The bridge hasn't answered yet. */
    private String requestedRestart() {
        this.mapped.add("m4u");
        this.reachable.add("m4u");
        this.request(BridgeMessage.Action.RESTART, "m4u");
        return this.sentRequest("m4u").id();
    }

    private void bridgeSchedules(final String id, final int seconds) {
        this.from("m4u", "{\"v\":2,\"type\":\"countdown-scheduled\",\"id\":\"" + id + "\",\"action\":\"restart\",\"seconds\":" + seconds + "}");
    }

    /** From the bridge's answer to {@code seconds} later: RESTARTING until the end, then one Pelican call. */
    private void runsToItsEndWithOnePelicanCall(final int seconds) {
        assertEquals(BridgeService.Kind.SCHEDULED, this.reports.getLast().kind());
        for (int second = 1; second < seconds; second++) {
            this.clock.advance(Duration.ofSeconds(1));
            this.service.tick();
            assertFalse(this.reported().contains(BridgeService.Kind.OVER), "the answer proves the server was alive");
            assertEquals(ServerState.RESTARTING, this.network.state("m4u").state());
            assertTrue(this.powered.isEmpty(), "not before the end");
        }
        // The early move left nobody on it; Pelican ends the countdown.
        this.reachable.remove("m4u");
        this.clock.advance(Duration.ofSeconds(1));
        this.service.tick();
        assertEquals(List.of("m4u restart"), this.powered);
        this.pastTheEnd();
        assertEquals(List.of("m4u restart"), this.powered, "exactly once");
    }

    @Test
    void f9AFailedPingBetweenTheRequestAndTheAnswerDoesntEndTheCountdown() {
        final String id = this.requestedRestart();
        this.clock.advance(Duration.ofMillis(2500));
        this.states.ping("m4u", Reachability.down(this.clock.instant()), 7);
        this.service.tick();
        this.clock.advance(Duration.ofSeconds(1));
        this.bridgeSchedules(id, 60);
        this.runsToItsEndWithOnePelicanCall(60);
    }

    @Test
    void f9FailedPingsBeforeALateAnswerDontEndTheCountdown() {
        final String id = this.requestedRestart();
        for (int i = 0; i < 2; i++) {
            this.clock.advance(Duration.ofSeconds(5));
            this.states.ping("m4u", Reachability.down(this.clock.instant()), 7);
            this.service.tick();
        }
        this.clock.advance(Duration.ofSeconds(2));
        this.service.tick();
        assertEquals(BridgeService.Kind.NO_ANSWER, this.reports.getLast().kind(), "12 s without an answer (F2)");
        this.bridgeSchedules(id, 60);
        this.runsToItsEndWithOnePelicanCall(60);
    }

    @Test
    void f9APingStartedBeforeTheRequestThatFailsBeforeTheAnswerDoesntEndTheCountdown() {
        final CompletableFuture<Reachability> slow = new CompletableFuture<>();
        final ServerStatusTracker tracker = new ServerStatusTracker(server -> slow, this.registered::contains, this.clock, this.logger);
        tracker.onResult((server, result) -> this.states.ping(server, result, 7));
        tracker.watch("test", List.of("m4u"));
        this.clock.advance(Duration.ofSeconds(2));
        final String id = this.requestedRestart();
        this.clock.advance(Duration.ofMillis(500));
        slow.completeExceptionally(new java.util.concurrent.TimeoutException("no answer in 2.5 s"));
        assertEquals(this.clock.instant(), this.states.lastDown("m4u"), "it failed after the request");
        this.clock.advance(Duration.ofMillis(500));
        this.bridgeSchedules(id, 60);
        this.runsToItsEndWithOnePelicanCall(60);
    }

    @Test
    void f9ACrashAfterTheAnswerStillEndsTheCountdownAndStaffAreTold() {
        final String id = this.requestedRestart();
        this.clock.advance(Duration.ofSeconds(1));
        this.states.ping("m4u", Reachability.down(this.clock.instant()), 7);
        this.clock.advance(Duration.ofSeconds(1));
        this.bridgeSchedules(id, 60);
        this.clock.advance(Duration.ofSeconds(1));
        this.states.crash("m4u");
        this.service.tick();
        assertEquals(BridgeService.Kind.OVER, this.reports.getLast().kind());
        this.pastTheEnd();
        assertTrue(this.powered.isEmpty());
    }

    @Test
    void f9AnUpdateAfterACrashDoesntBringTheCountdownBack() {
        final String id = this.requestedRestart();
        this.clock.advance(Duration.ofSeconds(1));
        this.bridgeSchedules(id, 60);
        this.clock.advance(Duration.ofSeconds(20));
        this.states.crash("m4u");
        // The update comes before the next tick, so the crash hasn't been handled yet ...
        this.clock.advance(Duration.ofMillis(300));
        this.bridgeSchedules(id, 40);
        this.service.tick();
        assertEquals(BridgeService.Kind.OVER, this.reports.getLast().kind());
        // ... and another one after it.
        this.clock.advance(Duration.ofSeconds(1));
        this.bridgeSchedules(id, 39);
        this.pastTheEnd();
        assertTrue(this.powered.isEmpty());
        assertEquals(1, this.reported().stream().filter(BridgeService.Kind.SCHEDULED::equals).count());
        assertEquals(1, this.reported().stream().filter(BridgeService.Kind.OVER::equals).count(), "staff are told once");
    }

    // ---- F10: only an answered request, or an older one, is replaced ----------------------------

    /** Staff ask for a restart of m4u once more; returns the new countdown's id. */
    private String requestedAgain() {
        assertEquals(List.of(BridgeService.Kind.SENT), this.request(BridgeMessage.Action.RESTART, "m4u"));
        return this.sentRequest("m4u").id();
    }

    private void seconds(final int seconds) {
        for (int second = 0; second < seconds; second++) {
            this.clock.advance(Duration.ofSeconds(1));
            this.service.tick();
        }
    }

    /** The last answered countdown ends in {@code seconds}: one Pelican call then, none before or after. */
    private void onePelicanCallAfter(final int seconds) {
        this.seconds(seconds - 1);
        assertTrue(this.powered.isEmpty(), "not before the end of the last countdown");
        this.seconds(1);
        assertEquals(List.of("m4u restart"), this.powered);
        this.seconds(200);
        assertEquals(List.of("m4u restart"), this.powered, "exactly once");
    }

    @Test
    void f10ASecondRequestBeforeTheFirstAnswerIsCalledAtItsEnd() {
        final String first = this.requestedRestart();
        this.seconds(3);
        final String second = this.requestedAgain();
        this.seconds(1);
        this.bridgeSchedules(first, 60);
        this.bridgeSchedules(second, 90);
        this.onePelicanCallAfter(90);
        assertEquals(1, this.reported().stream().filter(BridgeService.Kind.REPLACED::equals).count(), "only the first one");
    }

    @Test
    void f10ASecondRequestAfterNoAnswerIsCalledAtItsEnd() {
        final String first = this.requestedRestart();
        this.seconds(12);
        assertEquals(BridgeService.Kind.NO_ANSWER, this.reports.getLast().kind());
        final String second = this.requestedAgain();
        this.seconds(3);
        this.bridgeSchedules(first, 60);
        this.bridgeSchedules(second, 90);
        this.onePelicanCallAfter(90);
    }

    @Test
    void f10TwoRequestsInTheSameInstantCountInTheirOrder() {
        final String first = this.requestedRestart();
        final String second = this.requestedAgain();
        this.seconds(1);
        this.bridgeSchedules(first, 60);
        this.bridgeSchedules(second, 90);
        this.onePelicanCallAfter(90);
    }

    @Test
    void f10AnUpdateOfTheBridgesOwnCountdownDoesntReplaceAnUnansweredRequest() {
        this.bridgeSchedules("local-1", 600);
        this.seconds(5);
        final String id = this.requestedRestart();
        this.seconds(1);
        // A player joins before the bridge handled the request: it sends its own countdown's time again.
        this.bridgeSchedules("local-1", 594);
        this.bridgeSchedules(id, 60);
        this.onePelicanCallAfter(60);
    }

    @Test
    void f10ARequestAfterTheFirstAnswerStillReplacesTheFirstCountdown() {
        final String first = this.requestedRestart();
        this.seconds(1);
        this.bridgeSchedules(first, 60);
        this.seconds(5);
        final String second = this.requestedAgain();
        this.seconds(1);
        this.bridgeSchedules(second, 90);
        assertTrue(this.reported().contains(BridgeService.Kind.REPLACED));
        this.onePelicanCallAfter(90);
    }

    @Test
    void f10IfOnlyTheSecondRequestIsAnsweredPelicanIsCalledOnce() {
        this.requestedRestart();
        this.seconds(3);
        final String second = this.requestedAgain();
        this.seconds(1);
        this.bridgeSchedules(second, 60);
        this.onePelicanCallAfter(60);
    }

    // ---- F2: a late answer re-arms the countdown ----------------------------------------------

    @Test
    void f2ALateCountdownScheduledAfterNoAnswerArmsTheCountdownAgain() {
        this.mapped.add("m4u");
        this.reachable.add("m4u");
        this.request(BridgeMessage.Action.RESTART, "m4u");
        final String id = this.sentRequest("m4u").id();
        this.clock.advance(Duration.ofSeconds(11));
        this.service.tick();
        assertEquals(BridgeService.Kind.NO_ANSWER, this.reports.getLast().kind());
        this.from("m4u", "{\"v\":2,\"type\":\"countdown-scheduled\",\"id\":\"" + id + "\",\"action\":\"restart\",\"seconds\":100}");
        assertEquals(BridgeService.Kind.SCHEDULED, this.reports.getLast().kind());
        this.clock.advance(Duration.ofSeconds(100));
        this.service.tick();
        assertEquals(List.of("m4u restart"), this.powered);
    }

    @Test
    void f2ALateAnswerDoesntArmACancelledOrReplacedCountdown() {
        this.mapped.add("m4u");
        this.reachable.add("m4u");
        this.request(BridgeMessage.Action.RESTART, "m4u");
        final String first = this.sentRequest("m4u").id();
        this.clock.advance(Duration.ofSeconds(11));
        this.service.tick();
        // Replaced: a countdown the bridge started itself.
        this.from("m4u", "{\"v\":2,\"type\":\"countdown-scheduled\",\"id\":\"local-1\",\"action\":\"restart\",\"seconds\":600}");
        this.from("m4u", "{\"v\":2,\"type\":\"countdown-scheduled\",\"id\":\"" + first + "\",\"action\":\"restart\",\"seconds\":60}");
        this.clock.advance(Duration.ofSeconds(700));
        this.service.tick();
        assertTrue(this.powered.isEmpty());
    }

    // ---- F5: cancel ----------------------------------------------------------------------------

    @Test
    void f5StaffGetTheCancelledConfirmationForOurOwnCountdown() {
        final String id = this.armedRestart();
        assertEquals(BridgeService.Kind.CANCEL_SENT,
            this.service.requestCancel(List.of("m4u"), BridgeMessage.Action.RESTART, "Adrian", this.reports::add).getFirst().kind());
        this.from("m4u", "{\"v\":2,\"type\":\"countdown-cancelled\",\"id\":\"" + id + "\"}");
        assertEquals(BridgeService.Kind.CANCELLED, this.reports.getLast().kind());
        assertEquals(1, this.reported().stream().filter(BridgeService.Kind.CANCELLED::equals).count(), "once");
    }

    @Test
    void f5RestartCancelOnlyCancelsARestartAndStopCancelOnlyAStop() {
        this.mapped.add("m4u");
        this.reachable.add("m4u");
        this.request(BridgeMessage.Action.STOP, "m4u");
        final String id = this.sentRequest("m4u").id();
        this.from("m4u", "{\"v\":2,\"type\":\"countdown-scheduled\",\"id\":\"" + id + "\",\"action\":\"stop\",\"seconds\":120}");
        final int sentBefore = this.sent.get("m4u").size();
        assertEquals(new BridgeService.Report("m4u", BridgeService.Kind.WRONG_ACTION, "stop"),
            this.service.requestCancel(List.of("m4u"), BridgeMessage.Action.RESTART, "Adrian", this.reports::add).getFirst());
        assertEquals(sentBefore, this.sent.get("m4u").size(), "nothing sent");
        assertEquals(ServerState.STOPPING, this.network.state("m4u").state());
        assertEquals(BridgeService.Kind.CANCEL_SENT,
            this.service.requestCancel(List.of("m4u"), BridgeMessage.Action.STOP, "Adrian", this.reports::add).getFirst().kind());
        // A countdown the bridge started itself counts by its action too.
        this.from("m4u", "{\"v\":2,\"type\":\"countdown-scheduled\",\"id\":\"local-2\",\"action\":\"restart\",\"seconds\":300}");
        assertEquals(BridgeService.Kind.WRONG_ACTION,
            this.service.requestCancel(List.of("m4u"), BridgeMessage.Action.STOP, "Adrian", this.reports::add).getFirst().kind());
    }

    @Test
    void aBackendCanNeverSendARequest() {
        this.from("m4u", "{\"v\":2,\"type\":\"countdown-request\",\"server\":\"m4u\",\"id\":\"r-7f3a\",\"action\":\"restart\",\"seconds\":120,"
            + "\"reason\":\"update\",\"ts\":1766200000,\"sig\":\"A2LeQhOKKBjKPmq4SvYih57yx2aHaofKd6oy4KacKe8\"}");
        assertEquals(1, this.service.status().getFirst().dropped().get(BridgeCodec.Problem.INVALID));
        assertTrue(this.powered.isEmpty());
    }

    @Test
    void manyServersSendingAtOnceStayConsistent() throws Exception {
        final List<Thread> threads = new ArrayList<>();
        for (int t = 0; t < 8; t++) {
            final String server = t % 2 == 0 ? "m4u" : "lobby";
            threads.add(Thread.ofPlatform().start(() -> {
                for (int i = 0; i < 100; i++) {
                    this.from(server, "{\"v\":2,\"type\":\"subscribe-states\"}");
                }
            }));
        }
        for (final Thread thread : threads) {
            thread.join();
        }
        for (final BridgeService.Status status : this.service.status()) {
            assertEquals(30, status.accepted(), status.server());
            assertEquals(370, status.rateLimited(), status.server());
        }
    }
}
