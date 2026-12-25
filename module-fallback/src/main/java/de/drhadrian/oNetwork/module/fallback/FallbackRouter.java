package de.drhadrian.oNetwork.module.fallback;

import de.drhadrian.oNetwork.api.server.Reachability;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * Picks the next fallback server from a chain: the first one Velocity knows, the player hasn't been
 * tried on during this move, and the last ping didn't find down. Pure logic, tested on its own.
 */
public final class FallbackRouter {

    private FallbackRouter() {
    }

    public static Optional<String> next(final List<String> chain, final Set<String> tried,
                                        final Function<String, Reachability> state, final Predicate<String> registered) {
        for (final String server : chain) {
            if (!tried.contains(server) && registered.test(server) && state.apply(server).state() != Reachability.State.DOWN) {
                return Optional.of(server);
            }
        }
        return Optional.empty();
    }
}
