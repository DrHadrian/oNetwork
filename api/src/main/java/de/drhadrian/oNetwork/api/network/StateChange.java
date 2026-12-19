package de.drhadrian.oNetwork.api.network;

/** A server's state changed (state, ETA, note or player cause). */
public record StateChange(ServerSnapshot before, ServerSnapshot after) {
}
