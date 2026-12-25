package de.drhadrian.oNetwork.motd;

import com.velocitypowered.api.event.proxy.ProxyPingEvent;
import com.velocitypowered.api.proxy.server.ServerPing;
import de.drhadrian.oNetwork.api.network.GroupInfo;
import de.drhadrian.oNetwork.api.network.GroupSnapshot;
import de.drhadrian.oNetwork.api.network.MotdProvider;
import de.drhadrian.oNetwork.api.network.Role;
import de.drhadrian.oNetwork.api.network.ServerState;
import de.drhadrian.oNetwork.text.TextsImpl;
import de.drhadrian.oNetwork.core.ProxyBridge;
import de.drhadrian.oNetwork.network.NetworkImpl;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.minimessage.translation.Argument;
import org.jspecify.annotations.Nullable;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.function.BooleanSupplier;

/**
 * The second line of the server list (MOTD): asks the {@link MotdProvider}s, highest priority first, and
 * puts the first line given below the first line of the description. The core's own provider (priority 0)
 * shows game groups that aren't online; it is skipped while kennytv's Maintenance plugin is loaded or
 * {@code motd.state-line} is off. Without a line the ping stays as it was.
 */
public final class MotdListener {

    /** kennytv's Maintenance plugin id. */
    public static final String MAINTENANCE_PLUGIN = "maintenance";

    private MotdListener() {
    }

    /** Registers the ping listener and the core's state line; the returned action removes both. */
    public static Runnable install(final ProxyBridge bridge, final NetworkImpl network, final TextsImpl texts, final BooleanSupplier stateLine) {
        final MotdProvider core = stateLineProvider(network, stateLine, Clock.systemUTC());
        final Runnable removeProvider = network.addMotd(core);
        final Runnable unlisten = bridge.listen(ProxyPingEvent.class, (short) 0, event -> apply(event, network, texts));
        return () -> {
            unlisten.run();
            removeProvider.run();
        };
    }

    static void apply(final ProxyPingEvent event, final NetworkImpl network, final TextsImpl texts) {
        final Locale locale = texts.defaultLocale();
        Component line = null;
        for (final MotdProvider provider : network.motdProviders()) {
            try {
                final Optional<Component> offered = provider.line(locale);
                if (offered.isPresent()) {
                    line = offered.get();
                    break;
                }
            } catch (final RuntimeException e) {
                // A failing provider never breaks the server list.
            }
        }
        if (line == null) {
            return;
        }
        final ServerPing ping = event.getPing();
        final Component description = firstLine(ping.getDescriptionComponent());
        final Component rendered = texts.render(line, locale);
        event.setPing(ping.asBuilder().description(Component.empty().append(description).append(Component.newline()).append(rendered)).build());
    }

    /** The core's line: the first game group (config order) that isn't online, e.g. "M4U is restarting (about 2 min)". */
    public static MotdProvider stateLineProvider(final NetworkImpl network, final BooleanSupplier enabled, final Clock clock) {
        return new MotdProvider() {
            @Override
            public int priority() {
                return 0;
            }

            @Override
            public Optional<Component> line(final Locale locale) {
                if (!enabled.getAsBoolean()) {
                    return Optional.empty();
                }
                for (final GroupInfo group : network.groups()) {
                    if (group.role() != Role.GAME) {
                        continue;
                    }
                    final GroupSnapshot state = network.groupState(group.name());
                    final Component line = stateLine(group.displayName(), state, clock.instant());
                    if (line != null) {
                        return Optional.of(line);
                    }
                }
                return Optional.empty();
            }
        };
    }

    static @Nullable Component stateLine(final String display, final GroupSnapshot state, final Instant now) {
        final String key = switch (state.state()) {
            case RESTARTING -> "restarting";
            case STARTING -> "starting";
            case STOPPING -> "stopping";
            case MAINTENANCE -> "maintenance";
            case CRASHED -> state.playerCause() == de.drhadrian.oNetwork.api.network.PlayerCause.RESTART ? "restarting" : "crashed";
            case OFFLINE -> "offline";
            case ONLINE, UNKNOWN -> null;
        };
        if (key == null) {
            return null;
        }
        if (state.eta() != null && (state.state() == ServerState.RESTARTING || state.state() == ServerState.CRASHED)) {
            final long minutes = Math.max(1, (Duration.between(now, state.eta()).toSeconds() + 59) / 60);
            return Component.translatable("onetwork.motd." + key + "-eta", Argument.string("server", display), Argument.numeric("minutes", minutes));
        }
        return Component.translatable("onetwork.motd." + key, Argument.string("server", display));
    }

    /** The part of {@code component} before its first line break. */
    static Component firstLine(final Component component) {
        return cut(component).component();
    }

    private record Cut(Component component, boolean ended) {
    }

    private static Cut cut(final Component component) {
        if (component instanceof final TextComponent text) {
            final int newline = text.content().indexOf('\n');
            if (newline >= 0) {
                return new Cut(text.content(text.content().substring(0, newline)).children(List.of()), true);
            }
        }
        final List<Component> kept = new ArrayList<>();
        for (final Component child : component.children()) {
            final Cut part = cut(child);
            kept.add(part.component());
            if (part.ended()) {
                return new Cut(component.children(kept), true);
            }
        }
        return new Cut(component.children(kept), false);
    }
}
