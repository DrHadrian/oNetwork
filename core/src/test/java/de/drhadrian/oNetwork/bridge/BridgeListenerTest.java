package de.drhadrian.oNetwork.bridge;

import com.velocitypowered.api.event.connection.PluginMessageEvent;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ServerConnection;
import com.velocitypowered.api.proxy.messages.ChannelRegistrar;
import com.velocitypowered.api.proxy.messages.MinecraftChannelIdentifier;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.server.ServerInfo;
import de.drhadrian.oNetwork.testing.FakeBridge;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** B1: the channel is registered, player messages are dropped, backend messages are never forwarded. */
class BridgeListenerTest {

    private static final byte[] STOPPING = "{\"v\":2,\"type\":\"stopping\"}".getBytes(StandardCharsets.UTF_8);

    private final ProxyServer proxy = mock(ProxyServer.class);
    private final ChannelRegistrar registrar = mock(ChannelRegistrar.class);
    private final de.drhadrian.oNetwork.testing.TestCore core = new de.drhadrian.oNetwork.testing.TestCore(null);
    private final BridgeService service = new BridgeService(this.core.network, server -> server.equals("m4u"), (server, data) -> false, null,
        new BridgeService.Power() {
            @Override
            public boolean canPower(final String server) {
                return false;
            }

            @Override
            public java.util.concurrent.CompletableFuture<de.drhadrian.oNetwork.pelican.PelicanClient.PowerResult> power(final String server,
                    final de.drhadrian.oNetwork.pelican.PelicanClient.Signal signal) {
                throw new AssertionError("never");
            }
        }, this.core.clock, org.slf4j.LoggerFactory.getLogger("test"));
    private final FakeBridge bridge = new FakeBridge();

    private Runnable install() {
        when(this.proxy.getChannelRegistrar()).thenReturn(this.registrar);
        return BridgeListener.install(this.proxy, this.bridge, this.service);
    }

    @Test
    void theChannelIsRegisteredAndRemovedAgain() {
        final Runnable uninstall = this.install();
        verify(this.registrar).register(BridgeListener.CHANNEL);
        assertEquals(1, this.bridge.listeners(PluginMessageEvent.class));
        uninstall.run();
        verify(this.registrar).unregister(BridgeListener.CHANNEL);
        assertEquals(0, this.bridge.listeners(PluginMessageEvent.class));
    }

    @Test
    void aMessageFromAPlayerIsDroppedAndNeverForwarded() {
        this.install();
        final Player player = mock(Player.class);
        final UUID id = UUID.randomUUID();
        when(player.getUniqueId()).thenReturn(id);
        when(player.getUsername()).thenReturn("Mallory");
        final ServerConnection target = mock(ServerConnection.class);
        final PluginMessageEvent event = new PluginMessageEvent(player, target, BridgeListener.CHANNEL, STOPPING);
        this.bridge.fire(event);
        assertFalse(event.getResult().isAllowed(), "handled: Velocity doesn't forward it to the backend");
        assertEquals(1, this.service.playerMessagesDropped());
        assertTrue(this.service.status().isEmpty(), "nothing reached the bridge logic");
    }

    @Test
    void aMessageFromABackendIsReadAndNeverForwardedToThePlayer() {
        this.install();
        final ServerConnection connection = mock(ServerConnection.class);
        when(connection.getServerInfo()).thenReturn(new ServerInfo("m4u", InetSocketAddress.createUnresolved("m4u", 25566)));
        final Player player = mock(Player.class);
        final PluginMessageEvent event = new PluginMessageEvent(connection, player, BridgeListener.CHANNEL, STOPPING);
        this.bridge.fire(event);
        assertFalse(event.getResult().isAllowed());
        assertEquals(1, this.service.status().getFirst().accepted());
        assertEquals("m4u", this.service.status().getFirst().server());
    }

    @Test
    void otherChannelsAreLeftAlone() {
        this.install();
        final Player player = mock(Player.class);
        final PluginMessageEvent event = new PluginMessageEvent(player, mock(ServerConnection.class),
            MinecraftChannelIdentifier.create("other", "channel"), STOPPING);
        this.bridge.fire(event);
        assertTrue(event.getResult().isAllowed());
        assertEquals(0, this.service.playerMessagesDropped());
    }

    @Test
    void ourHandlerRunsLastSoNoOtherPluginCanForwardTheMessageAgain() {
        assertEquals(Short.MIN_VALUE, BridgeListener.PRIORITY);
    }
}
