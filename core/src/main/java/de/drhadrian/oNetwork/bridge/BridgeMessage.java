package de.drhadrian.oNetwork.bridge;

import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Locale;

/** The messages of PROTOCOL.md, version 2. */
public sealed interface BridgeMessage {

    /** What happens at the end of a countdown. */
    enum Action {
        RESTART, STOP;

        public String wire() {
            return this.name().toLowerCase(Locale.ROOT);
        }

        static @Nullable Action of(final @Nullable String wire) {
            return "restart".equals(wire) ? RESTART : "stop".equals(wire) ? STOP : null;
        }
    }

    /** Why a bridge refused a request. */
    enum Why {
        DISABLED("disabled"), SERVER("server"), EXPIRED("expired"), REPLAY("replay"), SIGNATURE("signature"), INVALID("invalid"),
        UNKNOWN_COUNTDOWN("unknown-countdown");

        private final String wire;

        Why(final String wire) {
            this.wire = wire;
        }

        public String wire() {
            return this.wire;
        }

        static @Nullable Why of(final @Nullable String wire) {
            for (final Why why : values()) {
                if (why.wire.equals(wire)) {
                    return why;
                }
            }
            return null;
        }
    }

    /** Backend → proxy. */
    sealed interface FromBackend extends BridgeMessage
        permits Hello, CountdownScheduled, CountdownCancelled, CountdownEnded, Stopping, SubscribeStates, RequestRejected {
    }

    /** Proxy → backend. */
    sealed interface ToBackend extends BridgeMessage permits Request, States {
    }

    /** A signed proxy → backend request. */
    sealed interface Request extends ToBackend permits CountdownRequest, CancelRequest {
        String server();

        String id();

        long ts();

        String sig();
    }

    /** @param server the bridge's server-name, or null when not set; @param why when {@code requests} is false */
    record Hello(String bridge, @Nullable String server, boolean requests, @Nullable String why) implements FromBackend {
    }

    record CountdownScheduled(String id, Action action, int seconds, @Nullable String reason) implements FromBackend {
    }

    record CountdownCancelled(String id) implements FromBackend {
    }

    record CountdownEnded(String id) implements FromBackend {
    }

    record Stopping(@Nullable String id) implements FromBackend {
    }

    record SubscribeStates() implements FromBackend {
    }

    /** @param id the refused request's id ("" when it had no valid one) */
    record RequestRejected(String id, Why why) implements FromBackend {
    }

    record CountdownRequest(String server, String id, Action action, int seconds, @Nullable String reason, long ts, String sig)
        implements Request {
    }

    record CancelRequest(String server, String id, String countdown, long ts, String sig) implements Request {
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
