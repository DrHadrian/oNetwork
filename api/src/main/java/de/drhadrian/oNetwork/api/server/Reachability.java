package de.drhadrian.oNetwork.api.server;

import org.jspecify.annotations.Nullable;

import java.time.Instant;

/**
 * What the last ping of a server found.
 *
 * @param state     up, down or unknown (not pinged yet)
 * @param online    players online (when up and reported)
 * @param max       player limit (when up and reported; 0 if the server doesn't report one)
 * @param protocol  the protocol the server reported, or -1
 * @param version   the version name the server reported, or null
 * @param checkedAt when the ping finished (null when unknown)
 */
public record Reachability(State state, int online, int max, int protocol, @Nullable String version, @Nullable Instant checkedAt) {

    private static final Reachability UNKNOWN = new Reachability(State.UNKNOWN, 0, 0, -1, null, null);

    /** Without version information. */
    public Reachability(final State state, final int online, final int max, final @Nullable Instant checkedAt) {
        this(state, online, max, -1, null, checkedAt);
    }

    public static Reachability unknown() {
        return UNKNOWN;
    }

    public static Reachability up(final int online, final int max, final Instant at) {
        return new Reachability(State.UP, online, max, -1, null, at);
    }

    public static Reachability up(final int online, final int max, final int protocol, final @Nullable String version, final Instant at) {
        return new Reachability(State.UP, online, max, protocol, version, at);
    }

    public static Reachability down(final Instant at) {
        return new Reachability(State.DOWN, 0, 0, -1, null, at);
    }

    /** Up and at or above its player limit. */
    public boolean full() {
        return this.state == State.UP && this.max > 0 && this.online >= this.max;
    }

    public enum State { UP, DOWN, UNKNOWN }
}
