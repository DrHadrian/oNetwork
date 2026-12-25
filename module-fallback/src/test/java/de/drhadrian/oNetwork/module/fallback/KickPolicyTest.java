package de.drhadrian.oNetwork.module.fallback;

import de.drhadrian.oNetwork.api.server.Reachability;
import de.drhadrian.oNetwork.api.service.FallbackService.Cause;
import de.drhadrian.oNetwork.config.YamlFiles;
import de.drhadrian.oNetwork.config.YamlValues;
import net.kyori.adventure.text.Component;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

class KickPolicyTest {

    private static final Instant NOW = Instant.parse("2026-12-18T12:00:00Z");
    private static final Optional<Component> SHUTDOWN = Optional.of(Component.translatable("multiplayer.disconnect.server_shutdown"));
    private static final Optional<Component> BAN = Optional.of(Component.text("You are banned from this server."));

    private final FallbackSettings settings = FallbackSettings.read(new YamlValues("fallback.yml", YamlFiles.values("""
        chains:
          m4u: [lobby, hub]
        default-chain: [lobby]
        """)));
    private final KickClassifier classifier = KickClassifier.of(this.settings);
    private final Map<String, Reachability> states = new HashMap<>();
    private final Set<String> registered = Set.of("m4u", "lobby", "hub");

    private KickPolicy.Decision decide(final KickPolicy.Kick kick) {
        return KickPolicy.decide(this.settings, this.classifier, kick,
            server -> this.states.getOrDefault(server, Reachability.unknown()), this.registered::contains, NOW);
    }

    @Test
    void aRestartOfTheCurrentServerMovesThePlayerToTheLobby() {
        final KickPolicy.Decision decision = this.decide(new KickPolicy.Kick("m4u", "m4u", SHUTDOWN, Optional.empty(), true));
        final KickPolicy.Redirect redirect = assertInstanceOf(KickPolicy.Redirect.class, decision);
        assertEquals(new FallbackTracker.Pending("m4u", "lobby", Cause.RESTART, false, Set.of("m4u", "lobby"), NOW), redirect.pending());
    }

    @Test
    void aLostConnectionIsACrashMove() {
        final KickPolicy.Redirect redirect = assertInstanceOf(KickPolicy.Redirect.class,
            this.decide(new KickPolicy.Kick("m4u", null, Optional.empty(), Optional.empty(), true)));
        assertEquals(Cause.CRASH, redirect.pending().cause());
    }

    @Test
    void aBanIsPassedThroughAndNeverMoved() {
        assertInstanceOf(KickPolicy.PassThrough.class, this.decide(new KickPolicy.Kick("m4u", "m4u", BAN, Optional.empty(), true)));
        assertInstanceOf(KickPolicy.PassThrough.class, this.decide(new KickPolicy.Kick("m4u", null, BAN, Optional.empty(), false)),
            "also on the first connection");
    }

    @Test
    void aRefusedSwitchIsLeftToVelocity() {
        assertInstanceOf(KickPolicy.Untouched.class, this.decide(new KickPolicy.Kick("m4u", "lobby", SHUTDOWN, Optional.empty(), true)));
        assertInstanceOf(KickPolicy.Untouched.class, this.decide(new KickPolicy.Kick("m4u", "lobby", BAN, Optional.empty(), true)));
    }

    @Test
    void downFallbacksAreSkippedAndNoneLeftMeansOurDisconnect() {
        this.states.put("lobby", Reachability.down(NOW));
        final KickPolicy.Redirect redirect = assertInstanceOf(KickPolicy.Redirect.class,
            this.decide(new KickPolicy.Kick("m4u", "m4u", SHUTDOWN, Optional.empty(), true)));
        assertEquals("hub", redirect.pending().to());
        this.states.put("hub", Reachability.down(NOW));
        assertEquals(new KickPolicy.Disconnect("m4u"), this.decide(new KickPolicy.Kick("m4u", "m4u", SHUTDOWN, Optional.empty(), true)));
    }

    @Test
    void aFallbackThatFailsContinuesTheSameMoveWithoutTryingAServerTwice() {
        final FallbackTracker.Pending first = new FallbackTracker.Pending("m4u", "lobby", Cause.RESTART, false, Set.of("m4u", "lobby"), NOW);
        // The lobby refused the connection (no message): the next of m4u's chain, same cause, same origin.
        final KickPolicy.Redirect redirect = assertInstanceOf(KickPolicy.Redirect.class,
            this.decide(new KickPolicy.Kick("lobby", "m4u", Optional.empty(), Optional.of(first), true)));
        assertEquals(new FallbackTracker.Pending("m4u", "hub", Cause.RESTART, false, Set.of("m4u", "lobby", "hub"), NOW), redirect.pending());
        final FallbackTracker.Pending second = redirect.pending();
        assertEquals(new KickPolicy.Disconnect("m4u"), this.decide(new KickPolicy.Kick("hub", "m4u", Optional.empty(), Optional.of(second), true)));
    }

    @Test
    void aBanOnTheFallbackEndsTheMoveWithTheBan() {
        final FallbackTracker.Pending first = new FallbackTracker.Pending("m4u", "lobby", Cause.RESTART, false, Set.of("m4u", "lobby"), NOW);
        assertInstanceOf(KickPolicy.PassThrough.class, this.decide(new KickPolicy.Kick("lobby", "m4u", BAN, Optional.of(first), true)));
    }

    @Test
    void aFailedFirstConnectionIsMarkedInitial() {
        final KickPolicy.Redirect redirect = assertInstanceOf(KickPolicy.Redirect.class,
            this.decide(new KickPolicy.Kick("m4u", null, Optional.empty(), Optional.empty(), false)));
        assertTrue(redirect.pending().initial());
    }

    @Test
    void serversWithoutAChainUseTheDefaultChain() {
        final KickPolicy.Redirect redirect = assertInstanceOf(KickPolicy.Redirect.class,
            this.decide(new KickPolicy.Kick("hub", "hub", SHUTDOWN, Optional.empty(), true)));
        assertEquals("lobby", redirect.pending().to());
        assertEquals(new KickPolicy.Disconnect("lobby"), this.decide(new KickPolicy.Kick("lobby", "lobby", SHUTDOWN, Optional.empty(), true)),
            "the lobby's own chain is only the lobby itself");
    }
}
