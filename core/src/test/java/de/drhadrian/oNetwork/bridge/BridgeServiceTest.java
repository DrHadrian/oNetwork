package de.drhadrian.oNetwork.bridge;

import de.drhadrian.oNetwork.api.network.ServerState;
import de.drhadrian.oNetwork.api.server.Reachability;
import de.drhadrian.oNetwork.config.YamlFiles;
import de.drhadrian.oNetwork.config.YamlValues;
import de.drhadrian.oNetwork.network.Groups;
import de.drhadrian.oNetwork.network.NetworkImpl;
import de.drhadrian.oNetwork.network.Versions;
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
        this.service = new BridgeService(this.network, this.registered::contains, (server, data) -> {
            if (!this.reachable.contains(server)) {
                return false;
            }
            final BridgeCodec.Decoded decoded = BridgeCodec.decode(data);
            this.sent.computeIfAbsent(server, s -> new CopyOnWriteArrayList<>()).add(((BridgeCodec.Decoded.Ok) decoded).message());
            return true;
        }, this.clock, this.logger);
        this.network.listenStates(this.service::stateChanged);
        this.states.ping("m4u", Reachability.up(10, 150, this.clock.instant()));
        this.states.ping("lobby", Reachability.up(2, 100, this.clock.instant()));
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
        this.from("m4u", "{\"v\":1,\"type\":\"restart-scheduled\",\"id\":\"daily\",\"seconds\":300}");
        assertEquals(ServerState.RESTARTING, this.network.state("m4u").state());
        assertEquals(ServerState.ONLINE, this.network.state("lobby").state());
        this.from("m4u", "{\"v\":1,\"type\":\"restart-cancelled\",\"id\":\"daily\"}");
        assertEquals(ServerState.ONLINE, this.network.state("m4u").state());
        this.from("ghost", "{\"v\":1,\"type\":\"stopping\"}");
        assertTrue(this.service.status().stream().noneMatch(status -> status.server().equals("ghost")), "unregistered servers are ignored");
    }

    @Test
    void theHelloNameIsOnlyAWarning() {
        this.from("m4u", "{\"v\":1,\"type\":\"hello\",\"bridge\":\"1.0.0\",\"server\":\"lobby\"}");
        final BridgeService.Status status = this.service.status().getFirst();
        assertEquals("1.0.0", status.bridgeVersion());
        assertNotNull(status.nameWarning());
        assertEquals(ServerState.ONLINE, this.network.state("lobby").state());
        this.from("m4u", "{\"v\":1,\"type\":\"hello\",\"bridge\":\"1.0.0\",\"server\":\"m4u\"}");
        assertNull(this.service.status().getFirst().nameWarning());
    }

    @Test
    void atMostThirtyMessagesPerTenSecondsPerServer() {
        for (int i = 0; i < 40; i++) {
            this.from("m4u", "{\"v\":1,\"type\":\"subscribe-states\"}");
        }
        BridgeService.Status status = this.service.status().getFirst();
        assertEquals(30, status.accepted());
        assertEquals(10, status.rateLimited());
        for (int i = 0; i < 5; i++) {
            this.from("lobby", "{\"v\":1,\"type\":\"subscribe-states\"}");
        }
        assertEquals(5, this.service.status().get(0).accepted(), "lobby has its own limit");
        this.clock.advance(Duration.ofSeconds(10));
        this.from("m4u", "{\"v\":1,\"type\":\"subscribe-states\"}");
        status = this.service.status().get(1);
        assertEquals(31, status.accepted());
    }

    @Test
    void badMessagesAreCountedAndAnUnknownVersionLoggedOnce() {
        this.from("m4u", "not json");
        this.from("m4u", "{\"v\":1,\"type\":\"launch-rockets\"}");
        this.from("m4u", "{\"v\":1,\"type\":\"restart-scheduled\",\"id\":\"x\",\"seconds\":0}");
        this.from("m4u", "{\"v\":1,\"type\":\"restart-request\",\"id\":\"x\",\"seconds\":5}");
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
        this.from("lobby", "{\"v\":1,\"type\":\"subscribe-states\"}");
        this.service.tick();
        assertEquals(1, this.sent.get("lobby").size());
        assertNull(this.sent.get("m4u"));
        final BridgeMessage.States first = (BridgeMessage.States) this.sent.get("lobby").getFirst();
        assertEquals(List.of("smp", "lobby"), first.groups().stream().map(BridgeMessage.GroupState::name).toList());
        assertEquals("M4U", first.groups().getFirst().display());
        assertEquals("ONLINE", first.groups().getFirst().state());
        // Changes within the same second wait for the next second.
        this.from("m4u", "{\"v\":1,\"type\":\"restart-scheduled\",\"id\":\"daily\",\"seconds\":60}");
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
        this.from("lobby", "{\"v\":1,\"type\":\"subscribe-states\"}");
        assertTrue(this.service.subscribed("lobby"));
        this.states.ping("lobby", Reachability.down(this.clock.instant()));
        assertFalse(this.service.subscribed("lobby"));
        this.from("lobby", "{\"v\":1,\"type\":\"subscribe-states\"}");
        this.from("lobby", "{\"v\":1,\"type\":\"stopping\"}");
        assertFalse(this.service.subscribed("lobby"));
    }

    @Test
    void restartRequestsGoToEachServerAndSayWhichWereUnreachable() {
        this.reachable.add("m4u");
        final List<BridgeService.RequestResult> results = this.service.requestRestart(List.of("m4u", "lobby"), 120, "update");
        assertTrue(results.get(0).sent());
        assertFalse(results.get(1).sent());
        assertNull(results.get(1).id());
        final BridgeMessage.RestartRequest request = (BridgeMessage.RestartRequest) this.sent.get("m4u").getFirst();
        assertEquals(120, request.seconds());
        assertEquals("update", request.reason());
        assertEquals(results.getFirst().id(), request.id());
        assertTrue(BridgeCodec.validId(request.id()));
    }

    @Test
    void aCancelGoesOnlyWhereACountdownRuns() {
        this.reachable.addAll(Set.of("m4u", "lobby"));
        this.from("m4u", "{\"v\":1,\"type\":\"restart-scheduled\",\"id\":\"r-1\",\"seconds\":120}");
        final List<BridgeService.RequestResult> results = this.service.requestCancel(List.of("m4u", "lobby"));
        assertEquals(new BridgeService.RequestResult("m4u", true, "r-1"), results.get(0));
        assertEquals(new BridgeService.RequestResult("lobby", false, null), results.get(1));
        assertEquals(List.of(new BridgeMessage.CancelRequest("r-1")), this.sent.get("m4u"));
    }

    @Test
    void manyServersSendingAtOnceStayConsistent() throws Exception {
        final List<Thread> threads = new ArrayList<>();
        for (int t = 0; t < 8; t++) {
            final String server = t % 2 == 0 ? "m4u" : "lobby";
            threads.add(Thread.ofPlatform().start(() -> {
                for (int i = 0; i < 100; i++) {
                    this.from(server, "{\"v\":1,\"type\":\"subscribe-states\"}");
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
