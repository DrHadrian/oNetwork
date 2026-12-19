package de.drhadrian.oNetwork.module.join;

import com.mojang.brigadier.CommandDispatcher;
import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.event.player.PlayerChooseInitialServerEvent;
import com.velocitypowered.api.permission.Tristate;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import de.drhadrian.oNetwork.api.health.HealthCheck;
import de.drhadrian.oNetwork.api.server.Reachability;
import de.drhadrian.oNetwork.core.ModuleContextImpl;
import de.drhadrian.oNetwork.testing.TestCore;
import de.drhadrian.oNetwork.text.Lang;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** The join module on a fake proxy: the real event, config, commands and checks. */
class JoinModuleTest {

    @TempDir
    Path folder;

    private final ProxyServer proxy = mock(ProxyServer.class);
    private final RegisteredServer m4u = mock(RegisteredServer.class);
    private final RegisteredServer lobby = mock(RegisteredServer.class);
    private final RegisteredServer velocityChoice = mock(RegisteredServer.class);
    private TestCore core;
    private Lang lang;
    private JoinModule module;
    private ModuleContextImpl context;

    @BeforeEach
    void setUp() throws Exception {
        when(this.proxy.getServer("m4u")).thenReturn(Optional.of(this.m4u));
        when(this.proxy.getServer("lobby")).thenReturn(Optional.of(this.lobby));
        this.core = new TestCore(this.proxy);
        this.lang = this.core.loadLang(this.folder);
        this.core.state("m4u", Reachability.up(10, 150, Instant.now()));
        this.core.state("lobby", Reachability.up(2, 100, Instant.now()));
        this.module = new JoinModule();
        this.context = this.core.context(this.module, TestCore.bundledConfig(this.module), this.folder);
        this.module.enable(this.context);
    }

    @AfterEach
    void tearDown() {
        this.lang.unload();
    }

    private static Player player(final String host) {
        final Player player = mock(Player.class);
        when(player.getVirtualHost()).thenReturn(Optional.ofNullable(host).map(h -> InetSocketAddress.createUnresolved(h, 25565)));
        when(player.hasPermission(anyString())).thenReturn(false);
        when(player.getProtocolVersion()).thenReturn(com.velocitypowered.api.network.ProtocolVersion.MINECRAFT_26_3);
        when(player.getUsername()).thenReturn("Steve");
        return player;
    }

    private Optional<RegisteredServer> join() {
        final PlayerChooseInitialServerEvent event = new PlayerChooseInitialServerEvent(player(null), this.velocityChoice);
        this.core.bridge.fire(event);
        return event.getInitialServer();
    }

    @Test
    void playersLandOnM4uWhileItIsUp() {
        assertEquals(Optional.of(this.m4u), this.join());
    }

    @Test
    void playersLandInTheLobbyWhileM4uIsDown() {
        this.core.state("m4u", Reachability.down(Instant.now()));
        assertEquals(Optional.of(this.lobby), this.join());
    }

    @Test
    void velocitysChoiceStaysWhenNothingCanBeUsed() {
        this.core.state("m4u", Reachability.down(Instant.now()));
        this.core.state("lobby", Reachability.down(Instant.now()));
        assertEquals(Optional.of(this.velocityChoice), this.join());
    }

    @Test
    void aDisabledModuleLeavesTheChoiceAlone() {
        this.module.disable(this.context);
        this.context.close();
        assertEquals(0, this.core.bridge.listeners());
        assertEquals(List.of(), this.core.commands.subtrees());
        assertEquals(Optional.of(this.velocityChoice), this.join());
    }

    @Test
    void healthChecksAreGreenOnONetsSetup() throws Exception {
        for (final HealthCheck check : this.module.healthChecks()) {
            assertEquals(HealthCheck.State.OK, check.run().state(), check.id());
        }
        this.core.registered.remove("lobby");
        assertEquals(HealthCheck.State.WARN, this.module.healthChecks().getFirst().run().state());
    }

    @Test
    void theStatusCommandShowsTargetsAndTheNextServer() throws Exception {
        final List<String> lines = new ArrayList<>();
        final CommandSource staff = new CommandSource() {
            @Override
            public Tristate getPermissionValue(final String permission) {
                return permission.equals(Permissions.STATUS) ? Tristate.TRUE : Tristate.UNDEFINED;
            }

            @Override
            public void sendMessage(final Component message) {
                lines.add(PlainTextComponentSerializer.plainText().serialize(message));
            }
        };
        final CommandDispatcher<CommandSource> dispatcher = new CommandDispatcher<>();
        dispatcher.getRoot().addChild(this.core.commands.subtrees().getFirst());
        dispatcher.execute("join status", staff);
        assertEquals("Network » Join targets", lines.getFirst());
        assertTrue(lines.contains("  • m4u up (10/150)"), lines.toString());
        assertTrue(lines.contains("  • Last resort: lobby up (2/100)"), lines.toString());
        assertTrue(lines.getLast().contains("goes to m4u"), lines.toString());
    }

    @Test
    void manyJoinsAtOnceWhileM4uFlapsAlwaysGetAServer() throws Exception {
        final ExecutorService pool = Executors.newFixedThreadPool(8);
        final List<Future<?>> futures = new ArrayList<>();
        final List<Optional<RegisteredServer>> chosen = new CopyOnWriteArrayList<>();
        for (int i = 0; i < 2000; i++) {
            final int n = i;
            futures.add(pool.submit(() -> {
                if (n % 50 == 0) {
                    this.core.state("m4u", n % 100 == 0 ? Reachability.down(Instant.now()) : Reachability.up(1, 150, Instant.now()));
                }
                chosen.add(this.join());
                return null;
            }));
        }
        for (final Future<?> future : futures) {
            future.get(30, TimeUnit.SECONDS);
        }
        pool.shutdown();
        assertEquals(2000, chosen.size());
        assertTrue(chosen.stream().allMatch(choice -> choice.equals(Optional.of(this.m4u)) || choice.equals(Optional.of(this.lobby))));
    }
}
