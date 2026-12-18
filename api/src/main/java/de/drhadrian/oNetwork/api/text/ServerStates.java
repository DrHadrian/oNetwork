package de.drhadrian.oNetwork.api.text;

import de.drhadrian.oNetwork.api.server.Reachability;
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
}
