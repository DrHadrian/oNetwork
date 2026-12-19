package de.drhadrian.oNetwork.api.transfer;

import net.kyori.adventure.text.Component;
import org.jspecify.annotations.Nullable;

/** What a gate says about putting a player on a group. */
public sealed interface GateDecision permits GateDecision.Allow, GateDecision.Deny, GateDecision.Redirect, GateDecision.Wait {

    /** Go ahead. */
    record Allow() implements GateDecision {
    }

    /** Not there; {@code reason} is shown to the player. */
    record Deny(Component reason) implements GateDecision {
    }

    /** Somewhere else instead (a group or server name). */
    record Redirect(String target) implements GateDecision {
    }

    /** Not yet: the gate (the queue) takes care of the player and moves them later. */
    record Wait(@Nullable Component message) implements GateDecision {
    }

    GateDecision ALLOW = new Allow();
}
