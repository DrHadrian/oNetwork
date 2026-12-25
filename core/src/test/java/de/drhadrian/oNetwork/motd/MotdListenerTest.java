package de.drhadrian.oNetwork.motd;

import de.drhadrian.oNetwork.api.network.GroupSnapshot;
import de.drhadrian.oNetwork.api.network.PlayerCause;
import de.drhadrian.oNetwork.api.network.ServerState;
import de.drhadrian.oNetwork.api.server.Reachability;
import de.drhadrian.oNetwork.testing.TestCore;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TranslatableComponent;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MotdListenerTest {

    private static GroupSnapshot group(final ServerState state, final Instant eta, final PlayerCause cause) {
        return new GroupSnapshot("m4u", state, eta, cause, 0, 150, List.of());
    }

    @Test
    void theLineNamesTheStateAndTheMinutesLeft() {
        final Instant now = Instant.parse("2026-12-19T12:00:00Z");
        final TranslatableComponent restarting = assertInstanceOf(TranslatableComponent.class,
            MotdListener.stateLine("M4U", group(ServerState.RESTARTING, now.plusSeconds(61), PlayerCause.RESTART), now));
        assertEquals("onetwork.motd.restarting-eta", restarting.key());
        assertEquals("onetwork.motd.restarting", ((TranslatableComponent) MotdListener.stateLine("M4U",
            group(ServerState.CRASHED, null, PlayerCause.RESTART), now)).key(), "a crash during a countdown is shown as a restart");
        assertEquals("onetwork.motd.offline", ((TranslatableComponent) MotdListener.stateLine("M4U",
            group(ServerState.OFFLINE, null, PlayerCause.NONE), now)).key());
        assertNull(MotdListener.stateLine("M4U", group(ServerState.ONLINE, null, PlayerCause.NONE), now));
        assertNull(MotdListener.stateLine("M4U", group(ServerState.UNKNOWN, null, PlayerCause.NONE), now));
    }

    @Test
    void onlyTheFirstLineOfTheDescriptionIsKept() {
        final Component description = Component.text("o-net").append(Component.text(" SMP\nold second line"))
            .append(Component.text(" and more"));
        assertEquals("o-net SMP", PlainTextComponentSerializer.plainText().serialize(MotdListener.firstLine(description)));
        assertEquals("one line", PlainTextComponentSerializer.plainText().serialize(MotdListener.firstLine(Component.text("one line"))));
    }

    @Test
    void theProviderShowsTheFirstGameGroupThatIsNotOnlineAndCanBeTurnedOff() {
        final TestCore core = new TestCore(null);
        core.state("m4u", Reachability.up(0, 150, core.clock.instant()));
        core.state("lobby", Reachability.down(core.clock.instant()));
        core.groups("groups:\n  m4u:\n    display-name: M4U\n    servers: [m4u]\n  lobby:\n    role: hub\n    servers: [lobby]\n");
        final boolean[] on = {true};
        final var provider = MotdListener.stateLineProvider(core.network, () -> on[0], core.clock);
        assertEquals(Optional.empty(), provider.line(Locale.ENGLISH), "the lobby is a hub, m4u is online");
        core.serverStates.restartScheduled("m4u", "daily", 120);
        assertTrue(provider.line(Locale.ENGLISH).isPresent());
        on[0] = false;
        assertEquals(Optional.empty(), provider.line(Locale.ENGLISH), "off while kennytv's Maintenance runs");
    }
}
