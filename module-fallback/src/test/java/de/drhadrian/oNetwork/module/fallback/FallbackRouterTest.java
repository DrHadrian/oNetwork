package de.drhadrian.oNetwork.module.fallback;

import de.drhadrian.oNetwork.api.network.ServerState;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

class FallbackRouterTest {

    @Test
    void theFirstUsableUntriedKnownServerWins() {
        final TestProbe probe = new TestProbe("lobby", "hub", "limbo");
        assertEquals(Optional.of("lobby"), FallbackRouter.next(List.of("lobby", "hub"), Set.of("m4u"), probe));
        assertEquals(Optional.of("hub"), FallbackRouter.next(List.of("lobby", "hub"), Set.of("m4u", "lobby"), probe));
        assertEquals(Optional.of("limbo"), FallbackRouter.next(List.of("ghost", "limbo"), Set.of(), probe));
        assertEquals(Optional.empty(), FallbackRouter.next(List.of("lobby"), Set.of("lobby"), probe));
        assertEquals(Optional.empty(), FallbackRouter.next(List.of(), Set.of(), probe));
    }

    @Test
    void onlyOnlineOrNotYetKnownServersAreUsed() {
        final TestProbe probe = new TestProbe("lobby", "hub");
        for (final ServerState state : List.of(ServerState.OFFLINE, ServerState.CRASHED, ServerState.RESTARTING, ServerState.STOPPING,
            ServerState.STARTING, ServerState.MAINTENANCE)) {
            probe.state("lobby", state);
            assertEquals(Optional.of("hub"), FallbackRouter.next(List.of("lobby", "hub"), Set.of(), probe), state.name());
        }
        probe.state("lobby", ServerState.ONLINE);
        assertEquals(Optional.of("lobby"), FallbackRouter.next(List.of("lobby", "hub"), Set.of(), probe));
    }

    @Test
    void groupsGiveTheirEmptiestServerAndVersionsAndGatesAreRespected() {
        final TestProbe probe = new TestProbe("lobby-1", "lobby-2", "hub");
        probe.groups.put("lobby", List.of("lobby-1", "lobby-2"));
        probe.online.put("lobby-1", 40);
        probe.online.put("lobby-2", 5);
        assertEquals(Optional.of("lobby-2"), FallbackRouter.next(List.of("lobby", "hub"), Set.of(), probe));
        probe.wrongVersion.add("lobby-2");
        assertEquals(Optional.of("lobby-1"), FallbackRouter.next(List.of("lobby", "hub"), Set.of(), probe));
        probe.denied.add("lobby-1");
        assertEquals(Optional.of("hub"), FallbackRouter.next(List.of("lobby", "hub"), Set.of(), probe));
    }

    @Test
    void theEarlyMoveTargetIsTheFirstEntryWithAnOnlineServer() {
        final TestProbe probe = new TestProbe("lobby", "hub", "m4u");
        assertEquals(Optional.empty(), FallbackRouter.firstUsable(List.of("lobby", "hub"), Set.of("m4u"), probe), "nothing known online yet");
        probe.state("hub", ServerState.ONLINE);
        assertEquals(Optional.of(List.of("hub")), FallbackRouter.firstUsable(List.of("lobby", "hub"), Set.of("m4u"), probe));
        probe.state("lobby", ServerState.ONLINE);
        assertEquals(Optional.of(List.of("lobby", "hub")), FallbackRouter.firstUsable(List.of("lobby", "hub"), Set.of("m4u"), probe));
        probe.state("m4u", ServerState.ONLINE);
        assertEquals(Optional.of(List.of("hub")), FallbackRouter.firstUsable(List.of("m4u", "hub"), Set.of("m4u"), probe),
            "the server's own group is never a target");
    }
}
