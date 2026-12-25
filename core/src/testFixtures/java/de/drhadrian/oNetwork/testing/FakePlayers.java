package de.drhadrian.oNetwork.testing;

import com.velocitypowered.api.network.ProtocolVersion;
import com.velocitypowered.api.proxy.Player;
import de.drhadrian.oNetwork.transfer.PlayerDirectory;
import org.jspecify.annotations.Nullable;
import org.mockito.Mockito;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiFunction;

/**
 * Players for transfer tests: Mockito players with a name, a UUID and a version, the server each is on,
 * and a connect that succeeds (moving the player) unless {@link #connector} says otherwise.
 */
public final class FakePlayers implements PlayerDirectory {

    private final Map<UUID, Player> players = new ConcurrentHashMap<>();
    private final Map<UUID, String> servers = new ConcurrentHashMap<>();
    /** Connects made, per server. */
    public final Map<String, AtomicInteger> connects = new ConcurrentHashMap<>();
    /** Decides a connect; null result: success. Replace it in a test to make connects fail or hang. */
    public volatile BiFunction<Player, String, @Nullable CompletableFuture<ConnectResult>> connector = (player, server) -> null;

    /** A player on {@code server} (null: on none). */
    public Player add(final String name, final @Nullable String server) {
        return this.add(name, server, ProtocolVersion.MINECRAFT_26_3);
    }

    public Player add(final String name, final @Nullable String server, final ProtocolVersion version) {
        final Player player = Mockito.mock(Player.class);
        final UUID id = UUID.nameUUIDFromBytes(name.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        Mockito.when(player.getUniqueId()).thenReturn(id);
        Mockito.when(player.getUsername()).thenReturn(name);
        Mockito.when(player.getProtocolVersion()).thenReturn(version);
        this.players.put(id, player);
        if (server != null) {
            this.servers.put(id, server);
        }
        return player;
    }

    /** The player left the proxy. */
    public void remove(final Player player) {
        this.players.remove(player.getUniqueId());
        this.servers.remove(player.getUniqueId());
    }

    public @Nullable String on(final Player player) {
        return this.servers.get(player.getUniqueId());
    }

    public long countOn(final String server) {
        return this.servers.values().stream().filter(server::equals).count();
    }

    @Override
    public Optional<Player> player(final UUID id) {
        return Optional.ofNullable(this.players.get(id));
    }

    @Override
    public Optional<String> server(final Player player) {
        return Optional.ofNullable(this.servers.get(player.getUniqueId()));
    }

    @Override
    public CompletableFuture<ConnectResult> connect(final Player player, final String server) {
        this.connects.computeIfAbsent(server, s -> new AtomicInteger()).incrementAndGet();
        final CompletableFuture<ConnectResult> decided = this.connector.apply(player, server);
        if (decided != null) {
            return decided.thenApply(result -> {
                if (result.kind() == Kind.SUCCESS && this.players.containsKey(player.getUniqueId())) {
                    this.servers.put(player.getUniqueId(), server);
                }
                return result;
            });
        }
        if (this.players.containsKey(player.getUniqueId())) {
            this.servers.put(player.getUniqueId(), server);
        }
        return CompletableFuture.completedFuture(new ConnectResult(Kind.SUCCESS, null));
    }
}
