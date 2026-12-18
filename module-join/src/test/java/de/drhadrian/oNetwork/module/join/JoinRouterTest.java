package de.drhadrian.oNetwork.module.join;

import de.drhadrian.oNetwork.api.server.Reachability;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class JoinRouterTest {

    private final Map<String, Reachability> states = new HashMap<>();
    private Set<String> registered = Set.of("m4u", "lobby", "staff", "events");

    private static JoinSettings.Target target(final String server) {
        return new JoinSettings.Target(server, "", false);
    }

    private JoinRouter.Decision choose(final JoinSettings settings, final String host, final Predicate<String> permissions) {
        return JoinRouter.choose(settings, host, permissions,
            server -> this.states.getOrDefault(server, Reachability.unknown()), server -> this.registered.contains(server));
    }

    private static final JoinSettings O_NET = new JoinSettings(List.of(target("m4u"), target("lobby")), "lobby", Map.of());

    @Test
    void theFirstUsableTargetWins() {
        this.states.put("m4u", Reachability.up(10, 150, Instant.now()));
        assertEquals(new JoinRouter.Decision("m4u", JoinRouter.Source.TARGET), this.choose(O_NET, null, p -> false));
    }

    @Test
    void aServerNotPingedYetCountsAsUsable() {
        assertEquals("m4u", this.choose(O_NET, null, p -> false).server());
    }

    @Test
    void downAndFullTargetsAreSkipped() {
        this.states.put("m4u", Reachability.down(Instant.now()));
        assertEquals("lobby", this.choose(O_NET, null, p -> false).server());
        this.states.put("m4u", Reachability.up(150, 150, Instant.now()));
        assertEquals("lobby", this.choose(O_NET, null, p -> false).server());
    }

    @Test
    void aTargetAllowedWhenUnavailableIsUsedAnyway() {
        this.states.put("m4u", Reachability.down(Instant.now()));
        final JoinSettings settings = new JoinSettings(List.of(new JoinSettings.Target("m4u", "", true), target("lobby")), "", Map.of());
        assertEquals("m4u", this.choose(settings, null, p -> false).server());
    }

    @Test
    void permissionTargetsOnlyForPlayersWithThePermission() {
        final JoinSettings settings = new JoinSettings(
            List.of(new JoinSettings.Target("staff", "onetwork.join.target.staff", false), target("m4u")), "", Map.of());
        assertEquals("m4u", this.choose(settings, null, p -> false).server());
        assertEquals("staff", this.choose(settings, null, p -> p.equals("onetwork.join.target.staff")).server());
    }

    @Test
    void serversVelocityDoesntKnowAreSkipped() {
        this.registered = Set.of("lobby");
        assertEquals("lobby", this.choose(O_NET, null, p -> false).server());
    }

    @Test
    void theLastResortComesNextUnlessItIsDown() {
        final JoinSettings settings = new JoinSettings(List.of(target("m4u")), "lobby", Map.of());
        this.states.put("m4u", Reachability.down(Instant.now()));
        assertEquals(new JoinRouter.Decision("lobby", JoinRouter.Source.LAST_RESORT), this.choose(settings, null, p -> false));
        this.states.put("lobby", Reachability.up(150, 150, Instant.now()));
        assertEquals("lobby", this.choose(settings, null, p -> false).server(), "a full last resort is still used");
        this.states.put("lobby", Reachability.down(Instant.now()));
        final JoinRouter.Decision none = this.choose(settings, null, p -> false);
        assertNull(none.server(), "Velocity's own choice stays");
        assertEquals(JoinRouter.Source.NONE, none.source());
    }

    @Test
    void forcedHostsComeFirstAndFallThroughToTheTargets() {
        final JoinSettings settings = new JoinSettings(List.of(target("m4u")), "",
            Map.of("events.o-net.live", List.of(target("events"))));
        assertEquals(new JoinRouter.Decision("events", JoinRouter.Source.FORCED_HOST), this.choose(settings, "events.o-net.live", p -> false));
        assertEquals("m4u", this.choose(settings, "play.o-net.live", p -> false).server());
        this.states.put("events", Reachability.down(Instant.now()));
        assertEquals(new JoinRouter.Decision("m4u", JoinRouter.Source.TARGET), this.choose(settings, "events.o-net.live", p -> false));
    }

    @Test
    void hostnamesAreNormalized() {
        assertEquals("events.o-net.live", JoinSettings.normalizeHost("Events.O-Net.live."));
        assertEquals("events.o-net.live", JoinSettings.normalizeHost("events.o-net.live:25565"));
        assertNull(JoinSettings.normalizeHost(null));
        assertNull(JoinSettings.normalizeHost("  "));
        assertNull(JoinSettings.normalizeHost("bad host!"));
    }
}
