package de.drhadrian.oNetwork.module.fallback;

import de.drhadrian.oNetwork.api.server.Reachability;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

class FallbackRouterTest {

    private static Optional<String> next(final List<String> chain, final Set<String> tried, final Map<String, Reachability> states, final Set<String> registered) {
        return FallbackRouter.next(chain, tried, server -> states.getOrDefault(server, Reachability.unknown()), registered::contains);
    }

    @Test
    void theFirstReachableUntriedKnownServerWins() {
        final Set<String> registered = Set.of("lobby", "hub", "limbo");
        final Instant now = Instant.now();
        assertEquals(Optional.of("lobby"), next(List.of("lobby", "hub"), Set.of("m4u"), Map.of(), registered));
        assertEquals(Optional.of("hub"), next(List.of("lobby", "hub"), Set.of("m4u"), Map.of("lobby", Reachability.down(now)), registered));
        assertEquals(Optional.of("hub"), next(List.of("lobby", "hub"), Set.of("m4u", "lobby"), Map.of(), registered));
        assertEquals(Optional.of("limbo"), next(List.of("ghost", "limbo"), Set.of(), Map.of(), registered));
        assertEquals(Optional.empty(), next(List.of("lobby"), Set.of("lobby"), Map.of(), registered));
        assertEquals(Optional.empty(), next(List.of(), Set.of(), Map.of(), registered));
    }
}
