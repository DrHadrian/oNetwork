package de.drhadrian.oNetwork.transfer;

import com.velocitypowered.api.proxy.ConnectionRequestBuilder;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import net.kyori.adventure.text.Component;
import org.jspecify.annotations.Nullable;

import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** The player operations transfers need; {@link #velocity} on the proxy, fakes in tests. */
public interface PlayerDirectory {

    /** How a connect ended. */
    enum Kind { SUCCESS, ALREADY, FAILED }

    record ConnectResult(Kind kind, @Nullable Component reason) {
    }

    Optional<Player> player(UUID id);

    Optional<String> server(Player player);

    /** Never completes exceptionally. */
    CompletableFuture<ConnectResult> connect(Player player, String server);

    static PlayerDirectory velocity(final ProxyServer proxy) {
        return new PlayerDirectory() {
            @Override
            public Optional<Player> player(final UUID id) {
                return proxy.getPlayer(id);
            }

            @Override
            public Optional<String> server(final Player player) {
                return player.getCurrentServer().map(connection -> connection.getServerInfo().getName());
            }

            @Override
            public CompletableFuture<ConnectResult> connect(final Player player, final String server) {
                final Optional<RegisteredServer> target = proxy.getServer(server);
                if (target.isEmpty()) {
                    return CompletableFuture.completedFuture(new ConnectResult(Kind.FAILED, Component.text("unknown server " + server)));
                }
                return player.createConnectionRequest(target.get()).connect().handle((result, error) -> {
                    if (error != null || result == null) {
                        return new ConnectResult(Kind.FAILED, Component.text("connection failed"));
                    }
                    if (result.isSuccessful()) {
                        return new ConnectResult(Kind.SUCCESS, null);
                    }
                    if (result.getStatus() == ConnectionRequestBuilder.Status.ALREADY_CONNECTED) {
                        return new ConnectResult(Kind.ALREADY, null);
                    }
                    return new ConnectResult(Kind.FAILED, result.getReasonComponent().orElse(Component.text(result.getStatus().name().toLowerCase(java.util.Locale.ROOT))));
                });
            }
        };
    }
}
