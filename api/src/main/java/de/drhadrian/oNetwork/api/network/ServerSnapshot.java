package de.drhadrian.oNetwork.api.network;

import org.jspecify.annotations.Nullable;

import java.time.Instant;

/**
 * One server's state at a moment.
 *
 * @param server      Velocity server name
 * @param state       the staff state
 * @param eta         when it is expected back (a restart's end), or null
 * @param note        why, for staff ("during an announced restart", "announced restart didn't happen"), or null
 * @param playerCause what players are told
 * @param online      players online (last ping)
 * @param max         player limit (last ping; 0 = none reported)
 * @param protocol    protocol from the last ping, or -1
 * @param version     version name from the last ping, or null
 * @param changedAt   when {@code state} last changed
 * @param source      which source decided it: bridge, pelican, kick, connection, ping, or a module's state source
 */
public record ServerSnapshot(String server, ServerState state, @Nullable Instant eta, @Nullable String note,
                             PlayerCause playerCause, int online, int max, int protocol, @Nullable String version,
                             Instant changedAt, String source) {

    /** Up and at its player limit. */
    public boolean full() {
        return this.state == ServerState.ONLINE && this.max > 0 && this.online >= this.max;
    }
}
