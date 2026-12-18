package de.drhadrian.oNetwork.api.health;

import net.kyori.adventure.text.Component;
import org.jspecify.annotations.Nullable;

/**
 * One line of {@code /network status}. Checks are read-only: they never change data, players or servers.
 *
 * <p>The line's name is the lang key {@code onetwork.status.check.<id>} for the core's checks and
 * {@code onetwork.<module>.check.<id>} for a module's checks.
 */
public interface HealthCheck {

    /** Lowercase id, kebab-case; names the lang key. */
    String id();

    /** Fast checks also run on startup and reload; slow ones (that ping servers) only for {@code status}. */
    default boolean fast() {
        return true;
    }

    /** Runs the check. An exception counts as a failure (logged with its stack trace). */
    Result run() throws Exception;

    /** The outcome: the value shown, and for a warning or failure, why. */
    record Result(State state, Component value, @Nullable Component reason) {

        public static Result ok(final Component value) {
            return new Result(State.OK, value, null);
        }

        public static Result warn(final Component value, final Component reason) {
            return new Result(State.WARN, value, reason);
        }

        public static Result fail(final Component value, final Component reason) {
            return new Result(State.FAIL, value, reason);
        }
    }

    enum State { OK, WARN, FAIL }
}
