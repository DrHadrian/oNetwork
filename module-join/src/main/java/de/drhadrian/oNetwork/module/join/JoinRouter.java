package de.drhadrian.oNetwork.module.join;

import de.drhadrian.oNetwork.api.server.Reachability;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * Picks the first server for a joining player. Pure logic: it only reads what it is given, so the
 * event handler stays fast and every rule is tested on its own.
 *
 * <ol>
 *   <li>The player's forced host (the address they connected with), if it has targets.</li>
 *   <li>The targets in order.</li>
 *   <li>The last resort, unless the last ping found it down.</li>
 *   <li>Nothing: Velocity's own choice stays (its try list), so nobody is ever locked out.</li>
 * </ol>
 * A target is usable when Velocity knows the server, the player has its permission (if it has one) and
 * the last ping didn't find it down or full (or the target allows that). A server not pinged yet counts
 * as usable: Velocity tries it, and a failed connection is handled like any other.
 */
public final class JoinRouter {

    /** Where the choice came from. */
    public enum Source { FORCED_HOST, TARGET, LAST_RESORT, NONE }

    /** @param server the chosen Velocity server, or null to keep Velocity's choice */
    public record Decision(@Nullable String server, Source source) {
    }

    private JoinRouter() {
    }

    /**
     * @param host          the hostname the player connected with (normalized), or null
     * @param hasPermission the player's permissions
     * @param state         last ping result per server
     * @param registered    whether Velocity knows a server
     */
    public static Decision choose(final JoinSettings settings, final @Nullable String host, final Predicate<String> hasPermission,
                                  final Function<String, Reachability> state, final Predicate<String> registered) {
        if (host != null) {
            final List<JoinSettings.Target> forced = settings.forcedHosts().get(host);
            if (forced != null) {
                for (final JoinSettings.Target target : forced) {
                    if (usable(target, hasPermission, state, registered)) {
                        return new Decision(target.server(), Source.FORCED_HOST);
                    }
                }
            }
        }
        for (final JoinSettings.Target target : settings.targets()) {
            if (usable(target, hasPermission, state, registered)) {
                return new Decision(target.server(), Source.TARGET);
            }
        }
        final String lastResort = settings.lastResort();
        if (!lastResort.isEmpty() && registered.test(lastResort) && state.apply(lastResort).state() != Reachability.State.DOWN) {
            return new Decision(lastResort, Source.LAST_RESORT);
        }
        return new Decision(null, Source.NONE);
    }

    /** Whether a target can be used for this player right now. */
    public static boolean usable(final JoinSettings.Target target, final Predicate<String> hasPermission,
                                 final Function<String, Reachability> state, final Predicate<String> registered) {
        if (!registered.test(target.server())) {
            return false;
        }
        if (!target.permission().isEmpty() && !hasPermission.test(target.permission())) {
            return false;
        }
        if (target.whenUnavailable()) {
            return true;
        }
        final Reachability reachability = state.apply(target.server());
        return reachability.state() != Reachability.State.DOWN && !reachability.full();
    }
}
