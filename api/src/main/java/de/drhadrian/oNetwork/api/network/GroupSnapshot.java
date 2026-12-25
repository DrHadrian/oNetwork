package de.drhadrian.oNetwork.api.network;

import org.jspecify.annotations.Nullable;

import java.time.Instant;
import java.util.List;

/**
 * A group's state: the best state of its servers ({@link ServerState} order), unless a state source set
 * one on the group itself; the earliest ETA of its servers; players summed.
 */
public record GroupSnapshot(String group, ServerState state, @Nullable Instant eta, PlayerCause playerCause,
                            int online, int max, List<ServerSnapshot> servers) {

    public GroupSnapshot {
        servers = List.copyOf(servers);
    }
}
