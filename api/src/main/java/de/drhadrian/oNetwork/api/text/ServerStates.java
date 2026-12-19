package de.drhadrian.oNetwork.api.text;

import de.drhadrian.oNetwork.api.network.GroupSnapshot;
import de.drhadrian.oNetwork.api.network.ServerSnapshot;
import de.drhadrian.oNetwork.api.network.ServerState;
import de.drhadrian.oNetwork.api.server.Reachability;
import org.jspecify.annotations.Nullable;

import java.time.Duration;
import java.time.Instant;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.translation.Argument;

import java.util.Locale;

/** How a server's reachability is shown to staff ({@code onetwork.server.state.*}), the same in every module. */
public final class ServerStates {

    private ServerStates() {
    }

    /** "up (12/150)", "full (150/150)", "down", "not checked yet" in the viewer's language. */
    public static Component of(final Reachability reachability, final Format format, final Locale locale) {
        return switch (reachability.state()) {
            case UP -> reachability.max() > 0
                ? Component.translatable(reachability.full() ? "onetwork.server.state.full" : "onetwork.server.state.up",
                    Argument.component("online", format.integer(reachability.online(), locale)),
                    Argument.component("max", format.integer(reachability.max(), locale)))
                : Component.translatable("onetwork.server.state.up-no-limit",
                    Argument.component("online", format.integer(reachability.online(), locale)));
            case DOWN -> Component.translatable("onetwork.server.state.down");
            case UNKNOWN -> Component.translatable("onetwork.server.state.unknown");
        };
    }

    /** A server's state for staff: "online (12/150)", "restarting (back in about 2 min)", "crashed (during an announced restart)". */
    public static Component of(final ServerSnapshot snapshot, final Format format, final Locale locale) {
        return state(snapshot.state(), snapshot.online(), snapshot.max(), snapshot.eta(), snapshot.note(), format, locale);
    }

    /** A group's state for staff, the same way. */
    public static Component of(final GroupSnapshot snapshot, final Format format, final Locale locale) {
        return state(snapshot.state(), snapshot.online(), snapshot.max(), snapshot.eta(), null, format, locale);
    }

    private static Component state(final ServerState state, final int online, final int max, final @Nullable Instant eta,
                                   final @Nullable String note, final Format format, final Locale locale) {
        final Component base;
        if (state == ServerState.ONLINE) {
            base = max > 0
                ? Component.translatable(online >= max ? "onetwork.server.state.full" : "onetwork.server.state.up",
                    Argument.component("online", format.integer(online, locale)), Argument.component("max", format.integer(max, locale)))
                : Component.translatable("onetwork.server.state.up-no-limit", Argument.component("online", format.integer(online, locale)));
        } else if (eta != null) {
            base = Component.translatable("onetwork.server.state." + key(state) + "-eta",
                Argument.component("time", format.duration(positive(Duration.between(Instant.now(), eta)), locale)));
        } else {
            base = Component.translatable("onetwork.server.state." + key(state));
        }
        return note == null ? base : Component.translatable("onetwork.server.state.with-note", Argument.component("state", base),
            Argument.string("note", note));
    }

    private static Duration positive(final Duration duration) {
        return duration.isNegative() ? Duration.ZERO : duration;
    }

    /** The lang key part of a state: online, starting, restarting, stopping, maintenance, crashed, offline, unknown. */
    public static String key(final ServerState state) {
        return state.name().toLowerCase(Locale.ROOT);
    }
}
