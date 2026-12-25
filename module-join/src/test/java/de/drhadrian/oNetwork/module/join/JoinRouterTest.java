package de.drhadrian.oNetwork.module.join;

import de.drhadrian.oNetwork.api.network.PlayerCause;
import de.drhadrian.oNetwork.api.network.ServerSnapshot;
import de.drhadrian.oNetwork.api.network.ServerState;
import de.drhadrian.oNetwork.api.transfer.GateDecision;
import net.kyori.adventure.text.Component;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class JoinRouterTest {

    private final Map<String, ServerSnapshot> states = new HashMap<>();
    private final Map<String, List<String>> groups = new HashMap<>(Map.of(
        "m4u", List.of("m4u"), "lobby", List.of("lobby"), "events", List.of("events"),
        "smp", List.of("smp-1", "smp-2")));
    private final Set<String> wrongVersion = new HashSet<>();
    private final Map<String, GateDecision> gates = new HashMap<>();
    private final Set<String> permissions = new HashSet<>();

    private static JoinSettings.Target target(final String name) {
        return new JoinSettings.Target(name, "", false);
    }

    private static ServerSnapshot state(final String server, final ServerState state, final int online, final int max) {
        return new ServerSnapshot(server, state, null, null, PlayerCause.NONE, online, max, -1, null, Instant.now(), "test");
    }

    private void set(final String server, final ServerState state, final int online, final int max) {
        this.states.put(server, state(server, state, online, max));
    }

    private final JoinRouter.Probe probe = new JoinRouter.Probe() {
        @Override
        public List<String> servers(final String target) {
            return JoinRouterTest.this.groups.getOrDefault(target, List.of());
        }

        @Override
        public boolean permitted(final String permission) {
            return JoinRouterTest.this.permissions.contains(permission);
        }

        @Override
        public ServerSnapshot state(final String server) {
            return JoinRouterTest.this.states.getOrDefault(server, JoinRouterTest.state(server, ServerState.UNKNOWN, 0, 0));
        }

        @Override
        public boolean accepts(final String server) {
            return !JoinRouterTest.this.wrongVersion.contains(server);
        }

        @Override
        public String versions(final String server) {
            return "26.3";
        }

        @Override
        public GateDecision gate(final String server) {
            return JoinRouterTest.this.gates.getOrDefault(server, GateDecision.ALLOW);
        }
    };

    private JoinRouter.Decision choose(final JoinSettings settings, final String host) {
        return JoinRouter.choose(settings, host, this.probe);
    }

    private static final JoinSettings O_NET = new JoinSettings(List.of(target("m4u"), target("lobby")), "lobby", Map.of());

    @Test
    void theFirstUsableTargetWins() {
        this.set("m4u", ServerState.ONLINE, 10, 150);
        assertEquals(new JoinRouter.Decision("m4u", JoinRouter.Source.TARGET, null), this.choose(O_NET, null));
    }

    @Test
    void aServerNotPingedYetCountsAsUsable() {
        assertEquals("m4u", this.choose(O_NET, null).server());
    }

    @Test
    void offlineRestartingAndFullTargetsAreSkipped() {
        for (final ServerState state : List.of(ServerState.OFFLINE, ServerState.RESTARTING, ServerState.CRASHED, ServerState.STARTING,
            ServerState.STOPPING, ServerState.MAINTENANCE)) {
            this.set("m4u", state, 0, 0);
            assertEquals("lobby", this.choose(O_NET, null).server(), state.name());
        }
        this.set("m4u", ServerState.ONLINE, 150, 150);
        assertEquals("lobby", this.choose(O_NET, null).server());
    }

    @Test
    void aTargetAllowedWhenUnavailableIsUsedAnyway() {
        this.set("m4u", ServerState.OFFLINE, 0, 0);
        final JoinSettings settings = new JoinSettings(List.of(new JoinSettings.Target("m4u", "", true), target("lobby")), "", Map.of());
        assertEquals("m4u", this.choose(settings, null).server());
    }

    @Test
    void permissionTargetsOnlyForPlayersWithThePermission() {
        final JoinSettings settings = new JoinSettings(List.of(new JoinSettings.Target("events", "onetwork.join.events", false), target("lobby")),
            "", Map.of());
        assertEquals("lobby", this.choose(settings, null).server());
        this.permissions.add("onetwork.join.events");
        assertEquals("events", this.choose(settings, null).server());
    }

    @Test
    void forcedHostsComeFirstThenTheNormalTargets() {
        final JoinSettings settings = new JoinSettings(List.of(target("m4u")), "", Map.of("events.o-net.live", List.of(target("events"))));
        assertEquals(new JoinRouter.Decision("events", JoinRouter.Source.FORCED_HOST, null), this.choose(settings, "events.o-net.live"));
        this.set("events", ServerState.OFFLINE, 0, 0);
        assertEquals(new JoinRouter.Decision("m4u", JoinRouter.Source.TARGET, null), this.choose(settings, "events.o-net.live"));
    }

    @Test
    void theLastResortUnlessItIsKnownToBeDownThenVelocitysChoice() {
        final JoinSettings settings = new JoinSettings(List.of(target("m4u")), "lobby", Map.of());
        this.set("m4u", ServerState.OFFLINE, 0, 0);
        assertEquals(new JoinRouter.Decision("lobby", JoinRouter.Source.LAST_RESORT, null), this.choose(settings, null));
        this.set("lobby", ServerState.OFFLINE, 0, 0);
        assertEquals(new JoinRouter.Decision(null, JoinRouter.Source.NONE, null), this.choose(settings, null));
    }

    @Test
    void ofAGroupTheEmptiestUsableServerWins() {
        final JoinSettings settings = new JoinSettings(List.of(target("smp")), "", Map.of());
        this.set("smp-1", ServerState.ONLINE, 80, 100);
        this.set("smp-2", ServerState.ONLINE, 20, 100);
        assertEquals("smp-2", this.choose(settings, null).server());
        this.set("smp-2", ServerState.RESTARTING, 0, 0);
        assertEquals("smp-1", this.choose(settings, null).server());
    }

    @Test
    void aServerForAnotherVersionIsSkipped() {
        this.wrongVersion.add("m4u");
        assertEquals("lobby", this.choose(O_NET, null).server());
    }

    @Test
    void whenEveryServerWasSkippedForTheVersionThePlayerGetsTheVersionScreen() {
        this.wrongVersion.addAll(Set.of("m4u", "lobby"));
        assertEquals(new JoinRouter.Decision(null, JoinRouter.Source.VERSION, "26.3"), this.choose(O_NET, null));
    }

    @Test
    void downServersDontHideAVersionRefusalButAreNoRefusalThemselves() {
        // m4u doesn't take the version and lobby is down: every server looked at was skipped for the version.
        this.wrongVersion.add("m4u");
        this.set("lobby", ServerState.OFFLINE, 0, 0);
        final JoinRouter.Decision decision = this.choose(O_NET, null);
        assertEquals(JoinRouter.Source.VERSION, decision.source());
        // Only down servers: Velocity's own choice stays (never locked out by our rules).
        this.wrongVersion.clear();
        this.set("m4u", ServerState.OFFLINE, 0, 0);
        assertEquals(new JoinRouter.Decision(null, JoinRouter.Source.NONE, null), this.choose(O_NET, null));
    }

    @Test
    void gatesCanRefuseOrRedirect() {
        this.gates.put("m4u", new GateDecision.Deny(Component.text("maintenance")));
        assertEquals("lobby", this.choose(O_NET, null).server());
        this.gates.put("m4u", new GateDecision.Redirect("events"));
        assertEquals("events", this.choose(O_NET, null).server());
        this.gates.put("m4u", new GateDecision.Wait(null));
        assertEquals("lobby", this.choose(O_NET, null).server());
    }

    @Test
    void unknownTargetsAreSkipped() {
        final JoinSettings settings = new JoinSettings(List.of(target("nope"), target("lobby")), "", Map.of());
        assertEquals("lobby", this.choose(settings, null).server());
        assertNull(this.choose(new JoinSettings(List.of(target("nope")), "", Map.of()), null).server());
    }
}
