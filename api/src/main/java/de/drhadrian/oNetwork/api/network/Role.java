package de.drhadrian.oNetwork.api.network;

/** What a group is for. */
public enum Role {
    /** Where players wait (the lobby). */
    HUB,
    /** A game server (the SMP). */
    GAME,
    /** An event server. */
    EVENT
}
