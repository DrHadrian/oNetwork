package de.drhadrian.oNetwork.module.fallback;

import com.mojang.brigadier.CommandDispatcher;
import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.event.connection.DisconnectEvent;
import com.velocitypowered.api.network.ProtocolVersion;
import de.drhadrian.oNetwork.testing.FakeBridge;
import com.velocitypowered.api.event.player.KickedFromServerEvent;
import com.velocitypowered.api.event.player.ServerPostConnectEvent;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.ServerConnection;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import com.velocitypowered.api.proxy.server.ServerInfo;
import de.drhadrian.oNetwork.api.health.HealthCheck;
import de.drhadrian.oNetwork.api.server.Reachability;
import de.drhadrian.oNetwork.api.service.FallbackService;
import de.drhadrian.oNetwork.core.ModuleContextImpl;
import de.drhadrian.oNetwork.testing.TestCore;
import de.drhadrian.oNetwork.text.Lang;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import net.kyori.adventure.title.Title;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;

import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The fallback module on a fake proxy: the real kick, connect and quit events, messages and the service. */
class FallbackModuleTest {

    @TempDir
    Path folder;

    private final ProxyServer proxy = mock(ProxyServer.class);
    private final RegisteredServer m4u = server("m4u");
    private final RegisteredServer lobby = server("lobby");
    private TestCore core;
    private Lang lang;
    private FallbackModule module;
    private ModuleContextImpl context;

    private static RegisteredServer server(final String name) {
        final RegisteredServer server = mock(RegisteredServer.class);
        when(server.getServerInfo()).thenReturn(new ServerInfo(name, InetSocketAddress.createUnresolved(name, 25566)));
        return server;
    }

    /** A player whose current server the test can change. */
    private static final class TestPlayer {
        final Player player = mock(Player.class);
        final AtomicReference<@Nullable RegisteredServer> on = new AtomicReference<>();
        private final java.util.Map<RegisteredServer, ServerConnection> connections;

        TestPlayer(final String name, final @Nullable RegisteredServer start) {
            final UUID id = UUID.randomUUID();
            this.on.set(start);
            when(this.player.getUniqueId()).thenReturn(id);
            when(this.player.getUsername()).thenReturn(name);
            when(this.player.getEffectiveLocale()).thenReturn(Locale.ENGLISH);
            when(this.player.getProtocolVersion()).thenReturn(ProtocolVersion.MINECRAFT_26_3);
            // Connections are made up front: stubbing inside an answer would break Mockito.
            final java.util.Map<RegisteredServer, ServerConnection> connections = new java.util.concurrent.ConcurrentHashMap<>();
            when(this.player.getCurrentServer()).thenAnswer(invocation -> {
                final RegisteredServer current = this.on.get();
                return current == null ? Optional.empty() : Optional.ofNullable(connections.get(current));
            });
            this.connections = connections;
        }

        /** Makes {@code server} a server this player can be connected to. */
        TestPlayer knows(final RegisteredServer... servers) {
            for (final RegisteredServer server : servers) {
                final ServerInfo info = server.getServerInfo();
                final ServerConnection connection = mock(ServerConnection.class);
                when(connection.getServerInfo()).thenReturn(info);
                this.connections.put(server, connection);
            }
            return this;
        }

        List<String> messages() {
            final ArgumentCaptor<Component> captor = ArgumentCaptor.forClass(Component.class);
            verify(this.player, org.mockito.Mockito.atLeast(0)).sendMessage(captor.capture());
            return captor.getAllValues().stream().map(c -> PlainTextComponentSerializer.plainText().serialize(c)).toList();
        }
    }

    @BeforeEach
    void setUp() throws Exception {
        when(this.proxy.getServer("m4u")).thenReturn(Optional.of(this.m4u));
        when(this.proxy.getServer("lobby")).thenReturn(Optional.of(this.lobby));
        when(this.proxy.getAllPlayers()).thenReturn(List.of());
        this.core = new TestCore(this.proxy);
        this.lang = this.core.loadLang(this.folder);
        this.core.state("m4u", Reachability.up(10, 150, Instant.now()));
        this.core.state("lobby", Reachability.up(2, 100, Instant.now()));
        this.core.groups("""
            groups:
              m4u:
                role: game
                display-name: M4U
                servers: [m4u]
              lobby:
                role: hub
                display-name: Lobby
                servers: [lobby]
            """);
        when(this.proxy.getPlayer(any(UUID.class))).thenAnswer(invocation -> this.core.players.player(invocation.getArgument(0)));
        this.module = new FallbackModule(this.core.clock);
        this.context = this.core.context(this.module, TestCore.bundledConfig(this.module), this.folder);
        this.module.enable(this.context);
    }

    @AfterEach
    void tearDown() {
        this.lang.unload();
    }

    private KickedFromServerEvent kick(final TestPlayer player, final RegisteredServer from, final @Nullable Component reason) {
        final Component friendly = Component.text("friendly");
        final KickedFromServerEvent event = new KickedFromServerEvent(player.player, from, reason, friendly, false,
            KickedFromServerEvent.Notify.create(friendly));
        this.core.bridge.fire(event);
        return event;
    }

    private void arrive(final TestPlayer player, final RegisteredServer at) {
        final RegisteredServer previous = player.on.getAndSet(at);
        this.core.bridge.fire(new ServerPostConnectEvent(player.player, previous));
    }

    private FallbackService service() {
        return this.core.services.get(FallbackService.class).orElseThrow();
    }

    @Test
    void aRestartingM4uMovesThePlayerToTheLobbyAndTellsThem() {
        final TestPlayer steve = new TestPlayer("Steve", this.m4u).knows(this.m4u, this.lobby);
        this.arrive(steve, this.m4u);
        final KickedFromServerEvent event = this.kick(steve, this.m4u, Component.translatable("multiplayer.disconnect.server_shutdown"));
        final KickedFromServerEvent.RedirectPlayer redirect = assertInstanceOf(KickedFromServerEvent.RedirectPlayer.class, event.getResult());
        assertSame(this.lobby, redirect.getServer());
        assertEquals(List.of(), steve.messages(), "nothing is said before they arrive");
        this.arrive(steve, this.lobby);
        assertEquals(List.of("Network » M4U is restarting. You're in the Lobby for now."), steve.messages());
        verify(steve.player).showTitle(any(Title.class));
        final FallbackService.Move move = this.service().movedAway(steve.player.getUniqueId()).orElseThrow();
        assertEquals("m4u", move.from());
        assertEquals("lobby", move.to());
        assertEquals(FallbackService.Cause.RESTART, move.cause());
        assertEquals(1, this.service().kicksHandled());
    }

    @Test
    void aCrashGetsItsOwnMessage() {
        final TestPlayer steve = new TestPlayer("Steve", this.m4u).knows(this.m4u, this.lobby);
        this.arrive(steve, this.m4u);
        this.kick(steve, this.m4u, Component.translatable("velocity.error.internal-server-connection-error"));
        this.arrive(steve, this.lobby);
        assertEquals(List.of("Network » Lost connection to M4U. You're in the Lobby for now."), steve.messages());
    }

    @Test
    void aBanIsPassedThroughWithItsOwnMessage() {
        final TestPlayer steve = new TestPlayer("Steve", this.m4u).knows(this.m4u, this.lobby);
        this.arrive(steve, this.m4u);
        final Component ban = Component.text("You are banned from this server.");
        final KickedFromServerEvent event = this.kick(steve, this.m4u, ban);
        final KickedFromServerEvent.DisconnectPlayer disconnect = assertInstanceOf(KickedFromServerEvent.DisconnectPlayer.class, event.getResult());
        assertEquals(ban, disconnect.getReasonComponent());
        assertEquals(0, this.service().kicksHandled());
    }

    @Test
    void withTheLobbyDownTooThePlayerGetsAClearScreen() {
        this.core.state("lobby", Reachability.down(Instant.now()));
        final TestPlayer steve = new TestPlayer("Steve", this.m4u).knows(this.m4u, this.lobby);
        this.arrive(steve, this.m4u);
        final KickedFromServerEvent event = this.kick(steve, this.m4u, Component.text("Server closed"));
        final KickedFromServerEvent.DisconnectPlayer disconnect = assertInstanceOf(KickedFromServerEvent.DisconnectPlayer.class, event.getResult());
        assertEquals("Network\n\nM4U is not available right now.\nPlease try again in a few minutes.",
            PlainTextComponentSerializer.plainText().serialize(disconnect.getReasonComponent()));
    }

    @Test
    void aLobbyThatRefusesTheMoveEndsInTheScreenNotALoop() {
        final TestPlayer steve = new TestPlayer("Steve", this.m4u).knows(this.m4u, this.lobby);
        this.arrive(steve, this.m4u);
        this.kick(steve, this.m4u, Component.text("Server closed"));
        // The lobby couldn't be reached after all: Velocity reports it as a kick without a message.
        final KickedFromServerEvent second = this.kick(steve, this.lobby, null);
        assertInstanceOf(KickedFromServerEvent.DisconnectPlayer.class, second.getResult());
        assertEquals(1, this.service().kicksHandled(), "one move, one kick");
    }

    @Test
    void aRefusedSwitchIsLeftAlone() {
        final TestPlayer steve = new TestPlayer("Steve", this.lobby).knows(this.m4u, this.lobby);
        this.arrive(steve, this.lobby);
        final KickedFromServerEvent event = this.kick(steve, this.m4u, null);
        assertInstanceOf(KickedFromServerEvent.Notify.class, event.getResult());
    }

    @Test
    void aFailedFirstConnectionLandsInTheLobbyWithItsOwnMessage() {
        final TestPlayer alex = new TestPlayer("Alex", null).knows(this.m4u, this.lobby);
        final KickedFromServerEvent event = this.kick(alex, this.m4u, null);
        assertSame(this.lobby, assertInstanceOf(KickedFromServerEvent.RedirectPlayer.class, event.getResult()).getServer());
        this.arrive(alex, this.lobby);
        assertEquals(List.of("Network » M4U isn't available right now. You're in the Lobby for now."), alex.messages());
    }

    @Test
    void goingBackToM4uOrQuittingEndsTheMove() {
        final TestPlayer steve = new TestPlayer("Steve", this.m4u).knows(this.m4u, this.lobby);
        this.arrive(steve, this.m4u);
        this.kick(steve, this.m4u, Component.text("Server closed"));
        this.arrive(steve, this.lobby);
        this.arrive(steve, this.m4u);
        assertTrue(this.service().movedAway().isEmpty());
        this.kick(steve, this.m4u, Component.text("Server closed"));
        this.arrive(steve, this.lobby);
        assertEquals(1, this.service().movedAway().size());
        this.core.bridge.fire(new DisconnectEvent(steve.player, DisconnectEvent.LoginStatus.SUCCESSFUL_LOGIN));
        assertTrue(this.service().movedAway().isEmpty());
    }

    @Test
    void healthChecksAreGreenOnONetsSetup() throws Exception {
        for (final HealthCheck check : this.module.healthChecks()) {
            assertEquals(HealthCheck.State.OK, check.run().state(), check.id());
        }
        this.core.state("lobby", Reachability.down(Instant.now()));
        assertEquals(HealthCheck.State.WARN, this.module.healthChecks().get(1).run().state());
    }

    @Test
    void disablingRemovesTheServiceAndTheListeners() {
        this.module.disable(this.context);
        this.context.close();
        assertTrue(this.core.services.get(FallbackService.class).isEmpty());
        assertEquals(0, this.core.bridge.listeners());
        final TestPlayer steve = new TestPlayer("Steve", this.m4u).knows(this.m4u, this.lobby);
        final KickedFromServerEvent event = this.kick(steve, this.m4u, Component.text("Server closed"));
        assertInstanceOf(KickedFromServerEvent.Notify.class, event.getResult(), "Velocity's own result stays");
        verify(steve.player, never()).showTitle(any(Title.class));
    }

    @Test
    void manyKicksAtOnceAreAllHandled() throws Exception {
        final ExecutorService pool = Executors.newFixedThreadPool(8);
        final List<Future<KickedFromServerEvent>> futures = new ArrayList<>();
        final List<TestPlayer> players = new ArrayList<>();
        for (int i = 0; i < 300; i++) {
            final TestPlayer player = new TestPlayer("p" + i, this.m4u).knows(this.m4u, this.lobby);
            players.add(player);
            this.arrive(player, this.m4u);
        }
        for (final TestPlayer player : players) {
            futures.add(pool.submit(() -> this.kick(player, this.m4u, Component.text("Server closed"))));
        }
        for (final Future<KickedFromServerEvent> future : futures) {
            assertInstanceOf(KickedFromServerEvent.RedirectPlayer.class, future.get(30, TimeUnit.SECONDS).getResult());
        }
        pool.shutdown();
        assertEquals(300, this.service().kicksHandled());
    }

    // ---- 1.1: early moves, return, no double counting --------------------------------------------

    private void tick() {
        this.core.bridge.tasks().stream().filter(task -> Duration.ofSeconds(1).equals(task.period())).forEach(FakeBridge.FakeTask::run);
    }

    /** {@code count} players on m4u (FakePlayers), allowed to return. */
    private List<Player> onM4u(final int count) {
        final List<Player> players = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            final Player player = this.core.players.add("p" + i, "m4u");
            when(player.hasPermission(anyString())).thenReturn(true);
            players.add(player);
        }
        when(this.m4u.getPlayersConnected()).thenAnswer(invocation -> players.stream()
            .filter(player -> "m4u".equals(this.core.players.on(player))).toList());
        return players;
    }

    @Test
    void anAnnouncedRestartMovesPlayersEarlyInWavesAndOffersTheWayBack() throws Exception {
        final List<Player> players = this.onM4u(30);
        this.core.serverStates.restartScheduled("m4u", "daily", 60);
        this.tick();
        assertEquals(30, this.core.players.countOn("m4u"), "60 s before the end nobody moves yet");
        this.core.clock.advance(Duration.ofSeconds(49));
        this.tick();
        assertEquals(30, this.core.players.countOn("m4u"), "11 s before the end: lead 10 s, waves need 2 s + 5 s");
        this.core.clock.advance(Duration.ofSeconds(1));
        this.tick();
        assertEquals(20, this.core.players.countOn("lobby"), "first wave: 20 per second");
        this.core.transfers.tick();
        assertEquals(30, this.core.players.countOn("lobby"));
        assertEquals(30, this.service().movedAway().size());
        assertEquals(FallbackService.Cause.RESTART, this.service().movedAway().getFirst().cause());
        verify(players.getFirst()).sendMessage(any(Component.class));
        assertEquals(0, this.service().kicksHandled(), "early moves are no kicks");

        // The server goes down at the end and comes back: everyone gets a way back.
        this.core.clock.advance(Duration.ofSeconds(10));
        this.core.serverStates.countdownEnded("m4u", "daily");
        this.core.serverStates.ping("m4u", Reachability.down(this.core.clock.instant()));
        this.core.clock.advance(Duration.ofSeconds(30));
        this.core.serverStates.ping("m4u", Reachability.up(0, 150, this.core.clock.instant()));
        assertEquals(de.drhadrian.oNetwork.api.network.ServerState.ONLINE, this.core.network.state("m4u").state());
        final CommandDispatcher<CommandSource> dispatcher = new CommandDispatcher<>();
        dispatcher.getRoot().addChild(this.core.commands.subtrees().getFirst());
        final Player first = players.getFirst();
        dispatcher.execute("fallback return", first);
        assertEquals("m4u", this.core.players.on(first));
        assertEquals(29, this.core.players.countOn("lobby"));
    }

    @Test
    void f6ASlowPingDuringTheCountdownDoesntStopTheEarlyMove() {
        this.onM4u(30);
        this.core.serverStates.restartScheduled("m4u", "daily", 60);
        this.tick();
        // A lag spike: two pings time out, then it answers again.
        this.core.clock.advance(Duration.ofSeconds(20));
        this.core.serverStates.ping("m4u", Reachability.down(this.core.clock.instant()), 0);
        this.tick();
        this.core.clock.advance(Duration.ofSeconds(5));
        this.core.serverStates.ping("m4u", Reachability.down(this.core.clock.instant()), 0);
        this.tick();
        this.core.clock.advance(Duration.ofSeconds(5));
        this.core.serverStates.ping("m4u", Reachability.up(30, 150, this.core.clock.instant()), 30);
        this.tick();
        assertEquals(de.drhadrian.oNetwork.api.network.ServerState.RESTARTING, this.core.network.state("m4u").state());
        assertEquals(30, this.core.players.countOn("m4u"));
        this.core.clock.advance(Duration.ofSeconds(20));
        this.tick();
        assertEquals(20, this.core.players.countOn("lobby"), "the early move still starts 10 s + the waves before the end");
        this.core.transfers.tick();
        assertEquals(30, this.core.players.countOn("lobby"));
        assertEquals(0, this.service().kicksHandled());
    }

    @Test
    void aCancelledCountdownStopsTheEarlyMove() {
        this.onM4u(30);
        this.core.transfers.rate(new de.drhadrian.oNetwork.transfer.AdaptiveRate(5, false));
        this.core.serverStates.restartScheduled("m4u", "daily", 10);
        this.tick();
        assertEquals(5, this.core.players.countOn("lobby"));
        this.core.serverStates.restartCancelled("m4u", "daily");
        this.core.transfers.tick();
        assertEquals(5, this.core.players.countOn("lobby"), "the rest stay on m4u");
        assertTrue(this.core.transfers.active().isEmpty());
    }

    @Test
    void aKickedPlayerStillWaitingInAWaveIsMovedOnceByTheKickPath() {
        final List<Player> players = this.onM4u(3);
        this.core.transfers.rate(new de.drhadrian.oNetwork.transfer.AdaptiveRate(1, false));
        this.core.serverStates.restartScheduled("m4u", "daily", 10);
        this.tick();
        assertEquals(1, this.core.players.countOn("lobby"));
        // The server stops early and kicks the two still waiting.
        final Player waiting = players.get(2);
        // Read the UUID before stubbing: a mock call inside thenReturn(...) is an unfinished stubbing for Mockito.
        final UUID waitingId = waiting.getUniqueId();
        final TestPlayer kicked = new TestPlayer("p2", this.m4u).knows(this.m4u, this.lobby);
        when(kicked.player.getUniqueId()).thenReturn(waitingId);
        this.arrive(kicked, this.m4u);
        final KickedFromServerEvent event = this.kick(kicked, this.m4u, Component.text("Server closed"));
        assertInstanceOf(KickedFromServerEvent.RedirectPlayer.class, event.getResult());
        this.core.transfers.tick();
        this.core.transfers.tick();
        assertEquals(1, this.core.transfers.handle(1).orElseThrow().progress().skipped(), "withdrawn from the wave");
        assertEquals("m4u", this.core.players.on(waiting), "the transfer never moved the withdrawn player");
    }

    @Test
    void disablingDuringAWaveStopsIt() {
        this.onM4u(30);
        this.core.serverStates.restartScheduled("m4u", "daily", 10);
        this.tick();
        assertEquals(20, this.core.players.countOn("lobby"));
        this.module.disable(this.context);
        this.context.close();
        this.core.transfers.tick();
        assertEquals(10, this.core.players.countOn("m4u"), "the rest stay where they are");
        assertTrue(this.core.transfers.handle(1).orElseThrow().progress().cancelled());
    }

    @Test
    void aCrashDuringTheCountdownIsToldAsARestart() {
        this.core.serverStates.restartScheduled("m4u", "daily", 300);
        final TestPlayer steve = new TestPlayer("Steve", this.m4u).knows(this.m4u, this.lobby);
        this.arrive(steve, this.m4u);
        this.kick(steve, this.m4u, Component.translatable("velocity.error.internal-server-connection-error"));
        this.arrive(steve, this.lobby);
        assertEquals(List.of("Network » M4U is restarting. You're in the Lobby for now."), steve.messages());
        assertEquals(de.drhadrian.oNetwork.api.network.ServerState.CRASHED, this.core.network.state("m4u").state());
        assertEquals("during an announced restart", this.core.network.state("m4u").note());
    }

    @Test
    void anAnnouncedStopMovesPlayersEarlyWithTheStopMessageAndOffersNoWayBack() throws Exception {
        final List<Player> players = this.onM4u(3);
        this.core.serverStates.countdownScheduled("m4u", "r-stop", true, 10);
        this.tick();
        assertEquals(3, this.core.players.countOn("lobby"));
        assertEquals(FallbackService.Cause.STOP, this.service().movedAway().getFirst().cause());
        this.core.clock.advance(Duration.ofSeconds(10));
        this.core.serverStates.ping("m4u", Reachability.down(this.core.clock.instant()));
        this.core.clock.advance(Duration.ofSeconds(60));
        this.core.serverStates.ping("m4u", Reachability.up(0, 150, this.core.clock.instant()));
        assertEquals(de.drhadrian.oNetwork.api.network.ServerState.ONLINE, this.core.network.state("m4u").state());
        final CommandDispatcher<CommandSource> dispatcher = new CommandDispatcher<>();
        dispatcher.getRoot().addChild(this.core.commands.subtrees().getFirst());
        dispatcher.execute("fallback return", players.getFirst());
        assertEquals("lobby", this.core.players.on(players.getFirst()), "no way back after a stop");
    }
}
