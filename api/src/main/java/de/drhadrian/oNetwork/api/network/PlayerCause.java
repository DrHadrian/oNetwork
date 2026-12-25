package de.drhadrian.oNetwork.api.network;

/**
 * What players are told about a server that isn't available. Kept apart from the staff state: a crash
 * during an announced countdown is {@link ServerState#CRASHED} for staff but {@link #RESTART} for players.
 */
public enum PlayerCause {
    /** "is restarting". */
    RESTART,
    /** "lost connection". */
    CRASH,
    /** "is stopping". */
    STOP,
    /** Nothing special to tell. */
    NONE
}
