package de.drhadrian.oNetwork.bridge;

import org.jspecify.annotations.Nullable;

import java.util.List;

/** The messages of PROTOCOL.md, version 1. */
public sealed interface BridgeMessage {

    /** Backend → proxy. */
    sealed interface FromBackend extends BridgeMessage permits Hello, RestartScheduled, RestartCancelled, CountdownEnded, Stopping, SubscribeStates {
    }

    /** Proxy → backend. */
    sealed interface ToBackend extends BridgeMessage permits RestartRequest, CancelRequest, States {
    }

    record Hello(String bridge, String server) implements FromBackend {
    }

    record RestartScheduled(String id, int seconds, @Nullable String reason) implements FromBackend {
    }

    record RestartCancelled(String id) implements FromBackend {
    }

    record CountdownEnded(String id) implements FromBackend {
    }

    record Stopping(@Nullable String id) implements FromBackend {
    }

    record SubscribeStates() implements FromBackend {
    }

    record RestartRequest(String id, int seconds, @Nullable String reason) implements ToBackend {
    }

    record CancelRequest(String id) implements ToBackend {
    }

    /** One group in a {@code states} message; {@code eta} in Unix seconds or null. */
    record GroupState(String name, String display, String role, String state, @Nullable Long eta, int online, int max) {
    }

    /** {@code at} in Unix seconds. */
    record States(long at, List<GroupState> groups) implements ToBackend {

        public States {
            groups = List.copyOf(groups);
        }
    }
}
