package de.drhadrian.oNetwork.module.fallback;

import de.drhadrian.oNetwork.api.service.FallbackService.Cause;
import net.kyori.adventure.text.Component;
import org.jspecify.annotations.Nullable;

import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

/**
 * What to do with one kick from a backend. Pure logic (the event handler only applies the result):
 *
 * <ul>
 *   <li>The player is switching servers and the target refused them, and it isn't one of our moves:
 *       {@link Untouched} (Velocity keeps them where they are and tells them why).</li>
 *   <li>A real kick (ban, anticheat, whitelist, staff): {@link PassThrough}, the player is disconnected
 *       with that server's message, never moved.</li>
 *   <li>A stop, restart or lost connection: {@link Redirect} to the next fallback of the server's chain,
 *       or {@link Disconnect} with oNetwork's own screen when none is up. A fallback that fails too
 *       continues the same move with the next one; no server is tried twice.</li>
 * </ul>
 */
final class KickPolicy {

    /** What the handler does. */
    public sealed interface Decision permits Untouched, PassThrough, Redirect, Disconnect {
    }

    /** Leave Velocity's result alone. */
    public record Untouched() implements Decision {
    }

    /** Disconnect with the server's own kick message. */
    public record PassThrough() implements Decision {
    }

    /** Send the player to {@code pending.to()}. */
    public record Redirect(FallbackTracker.Pending pending) implements Decision {
    }

    /** No fallback is up: disconnect with oNetwork's screen naming {@code from}. */
    public record Disconnect(String from) implements Decision {
    }

    /**
     * One kick.
     *
     * @param kickedFrom    the server that kicked the player
     * @param currentServer the server the player is connected to, if any
     * @param reason        the backend's message; empty when the connection broke or couldn't be opened
     * @param pending       our move in progress for this player, if any
     * @param hasConnected  the player has reached a server through the proxy before
     */
    public record Kick(String kickedFrom, @Nullable String currentServer, Optional<Component> reason,
                       Optional<FallbackTracker.Pending> pending, boolean hasConnected) {
    }

    private KickPolicy() {
    }

    /**
     * @param chains       server → its fallback chain (groups or servers)
     * @param restartCause the cause players are told when the server's state says so (a crash during an
     *                     announced restart is told as a restart); null to go by the kick text
     */
    public static Decision decide(final Function<String, List<String>> chains, final KickClassifier classifier, final Kick kick,
                                  final FallbackRouter.Probe probe, final @Nullable Cause stateCause, final Instant now) {
        final Optional<FallbackTracker.Pending> pending = kick.pending();
        if (pending.isEmpty() && kick.currentServer() != null && !kick.currentServer().equals(kick.kickedFrom())) {
            return new Untouched();
        }
        final KickClassifier.Kind kind = classifier.classify(kick.reason());
        if (kind == KickClassifier.Kind.OTHER) {
            return new PassThrough();
        }
        final Cause byText = kind == KickClassifier.Kind.RESTART ? Cause.RESTART : Cause.CRASH;
        final Cause cause = pending.map(FallbackTracker.Pending::cause).orElse(stateCause != null ? stateCause : byText);
        final String from = pending.map(FallbackTracker.Pending::from).orElse(kick.kickedFrom());
        final boolean initial = pending.map(FallbackTracker.Pending::initial).orElse(!kick.hasConnected());
        final Set<String> tried = new HashSet<>(pending.map(FallbackTracker.Pending::tried).orElse(Set.of()));
        tried.add(kick.kickedFrom());
        tried.add(from);
        final Optional<String> next = FallbackRouter.next(chains.apply(from), tried, probe);
        if (next.isEmpty()) {
            return new Disconnect(from);
        }
        tried.add(next.get());
        return new Redirect(new FallbackTracker.Pending(from, next.get(), cause, initial, tried, now));
    }
}
