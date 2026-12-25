package de.drhadrian.oNetwork.api.transfer;

import org.jspecify.annotations.Nullable;

import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * Players to move.
 *
 * @param players       who (UUIDs; players who left by their turn are skipped)
 * @param target        a group or server name
 * @param cause         why (gates decide by it)
 * @param fallbackChain where the rest go if the target goes down mid-transfer (names, in order); empty =
 *                      they stay where they are. The fallback module passes the source's chain.
 * @param onArrival     called once per player who arrived (on a network thread; must be fast), or null
 */
public record TransferRequest(Collection<UUID> players, String target, TransferCause cause, List<String> fallbackChain,
                              @Nullable Consumer<Arrival> onArrival) {

    /** A player who arrived on {@code server}. */
    public record Arrival(UUID player, String server) {
    }

    public TransferRequest {
        players = List.copyOf(players);
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(cause, "cause");
        fallbackChain = List.copyOf(fallbackChain);
    }
}
