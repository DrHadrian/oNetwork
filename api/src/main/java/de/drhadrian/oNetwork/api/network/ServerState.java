package de.drhadrian.oNetwork.api.network;

/**
 * The state of a server or group. The order of the constants is the order used for a group's state
 * (the best state of its servers wins): {@code ONLINE} best, {@code UNKNOWN} worst.
 */
public enum ServerState {
    /** Answers pings; players can join. */
    ONLINE,
    /** The process is up (Pelican) but the server doesn't answer yet, or Pelican reports it starting. */
    STARTING,
    /** A restart is announced or under way (with an ETA when known). */
    RESTARTING,
    /** A clean stop is under way. */
    STOPPING,
    /** Set only by a registered state source (the maintenance module). */
    MAINTENANCE,
    /** The connection was lost without a planned stop. */
    CRASHED,
    /** Down, and nothing announced a return. */
    OFFLINE,
    /** No information yet. */
    UNKNOWN;

    /** Whether players can be sent here right now. */
    public boolean joinable() {
        return this == ONLINE;
    }
}
