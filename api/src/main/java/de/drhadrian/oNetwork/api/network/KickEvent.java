package de.drhadrian.oNetwork.api.network;

import java.time.Instant;
import java.util.UUID;

/**
 * A kick from a backend, as the fallback module classified it (for the metrics and alerts modules).
 *
 * @param kind restart, crash or a real kick passed through
 */
public record KickEvent(UUID player, String server, Kind kind, Instant at) {

    public enum Kind { RESTART, CRASH, REAL }
}
