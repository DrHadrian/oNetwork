package de.drhadrian.oNetwork.api.service;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Offered by the {@code fallback} module: which players were moved to a fallback server, from where,
 * why and when. Kept in memory (oNetwork 1.0.0); the planned {@code return} module uses it to send
 * players back once their server is up again.
 *
 * <p>Version {@value #VERSION}. Changing this interface is a reviewed change that names every consumer
 * (none yet).
 */
public interface FallbackService {

    /** Version of this interface. */
    int VERSION = 1;

    /** The player's move if they are still away from the server they were moved from (online, not back yet). */
    Optional<Move> movedAway(UUID player);

    /** Every player currently moved away, oldest move first. */
    List<Move> movedAway();

    /** Kicks the module turned into a move or its own disconnect screen since the proxy started. */
    long kicksHandled();

    /**
     * One move.
     *
     * @param player     the player's UUID
     * @param playerName their name when moved (display only)
     * @param from       Velocity server name they were moved away from
     * @param to         Velocity server name they were moved to
     * @param cause      why
     * @param at         when they arrived on {@code to}
     */
    record Move(UUID player, String playerName, String from, String to, Cause cause, Instant at) {

        public Move {
            Objects.requireNonNull(player, "player");
            Objects.requireNonNull(playerName, "playerName");
            Objects.requireNonNull(from, "from");
            Objects.requireNonNull(to, "to");
            Objects.requireNonNull(cause, "cause");
            Objects.requireNonNull(at, "at");
        }
    }

    /** Why a player was moved. */
    enum Cause {
        /** The server stopped or restarted on purpose. */
        RESTART,
        /** The connection to the server was lost (crash, network). */
        CRASH,
        /** Staff ran {@code /network fallback test}. */
        TEST,
        /** An announced stop (the server stays down): no way back is offered. Added in 1.1. */
        STOP
    }
}
