package de.drhadrian.oNetwork.bridge;

import com.velocitypowered.api.event.connection.PluginMessageEvent;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.ServerConnection;
import com.velocitypowered.api.proxy.messages.ChannelMessageSource;
import com.velocitypowered.api.proxy.messages.MinecraftChannelIdentifier;
import de.drhadrian.oNetwork.core.ProxyBridge;

/**
 * Velocity side of the bridge channel (B1): registers {@code onetwork:bridge} with the channel registrar
 * and handles every {@link PluginMessageEvent} on it. Every such message is marked handled first, so it is
 * never forwarded in either direction; player messages are dropped, backend messages go to the
 * {@link BridgeService} with the server name of the connection they came on.
 */
public final class BridgeListener {

    public static final MinecraftChannelIdentifier CHANNEL = MinecraftChannelIdentifier.create("onetwork", "bridge");

    /** Runs last ({@link Short#MIN_VALUE}), so another plugin's handler can't forward the message again. */
    static final short PRIORITY = Short.MIN_VALUE;

    private BridgeListener() {
    }

    /** Registers the channel and the listener; the returned action removes both. */
    public static Runnable install(final ProxyServer proxy, final ProxyBridge bridge, final BridgeService service) {
        proxy.getChannelRegistrar().register(CHANNEL);
        final Runnable unlisten = bridge.listen(PluginMessageEvent.class, PRIORITY, event -> handle(event, service));
        return () -> {
            unlisten.run();
            proxy.getChannelRegistrar().unregister(CHANNEL);
        };
    }

    /** Sends to a backend through one of its players (Velocity picks one). */
    public static BridgeService.Sender sender(final ProxyServer proxy) {
        return (server, data) -> proxy.getServer(server).map(registered -> registered.sendPluginMessage(CHANNEL, data)).orElse(false);
    }

    static void handle(final PluginMessageEvent event, final BridgeService service) {
        if (!CHANNEL.getId().equals(event.getIdentifier().getId())) {
            return;
        }
        event.setResult(PluginMessageEvent.ForwardResult.handled());
        final ChannelMessageSource source = event.getSource();
        if (source instanceof final Player player) {
            service.fromPlayer(player.getUniqueId(), player.getUsername());
        } else if (source instanceof final ServerConnection connection) {
            service.fromServer(connection.getServerInfo().getName(), event.getData());
        }
    }
}
