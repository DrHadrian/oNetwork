package de.drhadrian.oNetwork.api.transfer;

/** Why players are moved. */
public enum TransferCause {
    /** Staff ran /network send. */
    SEND,
    /** The fallback module moves players away from a server that stops, restarts or crashed. */
    FALLBACK,
    /** A player returns to the server they were moved away from. */
    RETURN,
    /** The later queue module admits a player. */
    QUEUE,
    /** Anything else. */
    OTHER
}
