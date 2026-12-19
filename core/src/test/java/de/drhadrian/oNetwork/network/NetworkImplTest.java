package de.drhadrian.oNetwork.network;

import de.drhadrian.oNetwork.api.network.GroupSnapshot;
import de.drhadrian.oNetwork.api.network.PlayerCause;
import de.drhadrian.oNetwork.api.network.ServerSnapshot;
import de.drhadrian.oNetwork.api.network.ServerState;
import de.drhadrian.oNetwork.api.network.StateSource;
import de.drhadrian.oNetwork.api.server.Reachability;
import de.drhadrian.oNetwork.testing.TestCore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Groups, versions, the group state (rule 8) and state sources (rule 1). */
class NetworkImplTest {

    private TestCore core;

    @BeforeEach
    void setUp() {
        this.core = new TestCore(null);
        for (final String server : List.of("smp-1", "smp-2", "lobby")) {
            this.core.state(server, Reachability.up(10, 100, 777, "Paper 26.3", this.core.clock.instant()));
        }
        this.core.groups("""
            groups:
              smp:
                display-name: M4U
                servers: [smp-1, smp-2]
              lobby:
                role: hub
                servers: [lobby]
                versions: [26.1-26.4]
            """);
    }

    private static ServerSnapshot server(final String name, final ServerState state, final Instant eta) {
        return new ServerSnapshot(name, state, eta, null, PlayerCause.NONE, 5, 100, -1, null, Instant.now(), "test");
    }

    @Test
    void theBestStateOfItsServersIsTheGroupsState() {
        final Instant soon = Instant.now().plusSeconds(30);
        final Instant later = Instant.now().plusSeconds(90);
        final List<ServerState> order = List.of(ServerState.ONLINE, ServerState.STARTING, ServerState.RESTARTING, ServerState.STOPPING,
            ServerState.MAINTENANCE, ServerState.CRASHED, ServerState.OFFLINE, ServerState.UNKNOWN);
        for (int better = 0; better < order.size(); better++) {
            for (int worse = better; worse < order.size(); worse++) {
                final GroupSnapshot group = NetworkImpl.combine("g", List.of(server("a", order.get(worse), null), server("b", order.get(better), null)), null);
                assertEquals(order.get(better), group.state(), order.get(better) + " vs " + order.get(worse));
            }
        }
        final GroupSnapshot restarting = NetworkImpl.combine("g", List.of(server("a", ServerState.RESTARTING, later),
            server("b", ServerState.RESTARTING, soon)), null);
        assertEquals(soon, restarting.eta(), "the earliest ETA");
        assertEquals(10, restarting.online());
        assertEquals(200, restarting.max());
        assertEquals(ServerState.MAINTENANCE, NetworkImpl.combine("g", List.of(server("a", ServerState.ONLINE, null)), ServerState.MAINTENANCE).state());
        assertEquals(ServerState.UNKNOWN, NetworkImpl.combine("g", List.of(), null).state());
    }

    @Test
    void namesResolveToGroupsOrServers() {
        assertEquals(List.of("smp-1", "smp-2"), this.core.network.resolve("smp"));
        assertEquals(List.of("smp-1"), this.core.network.resolve("smp-1"));
        assertEquals(List.of(), this.core.network.resolve("ghost"));
        assertEquals("M4U", this.core.network.displayName("smp"));
        assertEquals("M4U", this.core.network.displayName("smp-2"));
        assertEquals("ghost", this.core.network.displayName("ghost"));
    }

    @Test
    void versionsAutoTakeOnlyTheServersOwnVersionAndExplicitRangesTheirRange() {
        assertTrue(this.core.network.accepts("smp-1", 777));
        assertFalse(this.core.network.accepts("smp-1", 775), "auto: ViaVersion servers need an explicit list");
        assertEquals("26.3", this.core.network.versionsText("smp-1"), "the version name, not the server software");
        assertTrue(this.core.network.accepts("lobby", 775));
        assertTrue(this.core.network.accepts("lobby", 778));
        assertFalse(this.core.network.accepts("lobby", 779));
        assertEquals("26.1-26.4", this.core.network.versionsText("lobby"));
    }

    @Test
    void aServerNotPingedYetTakesEveryVersion() {
        this.core.registered.add("new");
        this.core.groups("groups:\n  fresh:\n    servers: [new]\n");
        assertTrue(this.core.network.accepts("new", 5));
    }

    @Test
    void aStateSourceOnAGroupOrServerWinsAndIsUndoneWhenRemoved() {
        final NetworkImpl.Registered registered = this.core.network.addStateSource("maintenance", 10);
        final StateSource source = registered.source();
        source.set("smp", ServerState.MAINTENANCE, "updates");
        assertEquals(ServerState.MAINTENANCE, this.core.network.groupState("smp").state());
        assertEquals(ServerState.ONLINE, this.core.network.state("smp-1").state(), "a group override stays on the group");
        source.set("smp-2", ServerState.MAINTENANCE, null);
        assertEquals(ServerState.MAINTENANCE, this.core.network.state("smp-2").state(), "a server name sets the server");
        assertThrows(IllegalStateException.class, () -> this.core.network.addStateSource("maintenance", 1));
        registered.remove().run();
        assertEquals(ServerState.ONLINE, this.core.network.groupState("smp").state());
        assertEquals(ServerState.ONLINE, this.core.network.state("smp-2").state());
    }
}
