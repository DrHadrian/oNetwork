package de.drhadrian.oNetwork.module.fallback;

import com.velocitypowered.api.event.connection.DisconnectEvent;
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
        this.module = new FallbackModule();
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
}
