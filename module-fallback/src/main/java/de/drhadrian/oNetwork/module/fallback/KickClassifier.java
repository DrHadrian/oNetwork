package de.drhadrian.oNetwork.module.fallback;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.TranslatableComponent;
import net.kyori.adventure.text.TranslationArgument;
import net.kyori.adventure.text.minimessage.MiniMessage;

import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * Decides what a kick from a backend means. The kick message is turned into plain text that also
 * contains every translation key in it (a Paper stop sends the key
 * {@code multiplayer.disconnect.server_shutdown}, which the client shows as "Server closed"), and each
 * configured entry is looked for in it, ignoring case. MiniMessage tags in entries are ignored.
 */
public final class KickClassifier {

    /** What a kick means. */
    public enum Kind {
        /** The server stopped or restarted on purpose: move the player. */
        RESTART,
        /** The connection was lost: move the player. */
        CRASH,
        /** A real kick (ban, anticheat, whitelist, staff): pass it through. */
        OTHER
    }

    private final List<String> restart;
    private final List<String> crash;
    private final boolean lostConnectionIsCrash;

    public KickClassifier(final List<String> restart, final List<String> crash, final boolean lostConnectionIsCrash) {
        this.restart = normalize(restart);
        this.crash = normalize(crash);
        this.lostConnectionIsCrash = lostConnectionIsCrash;
    }

    public static KickClassifier of(final FallbackSettings settings) {
        return new KickClassifier(settings.restartReasons(), settings.crashReasons(), settings.lostConnectionIsCrash());
    }

    private static List<String> normalize(final List<String> entries) {
        return entries.stream()
            .map(entry -> MiniMessage.miniMessage().stripTags(entry).strip().toLowerCase(Locale.ROOT))
            .filter(entry -> !entry.isEmpty())
            .toList();
    }

    /** @param reason the backend's kick message; empty when Velocity lost or couldn't open the connection */
    public Kind classify(final Optional<Component> reason) {
        if (reason.isEmpty()) {
            return this.lostConnectionIsCrash ? Kind.CRASH : Kind.OTHER;
        }
        final String text = searchable(reason.get());
        if (this.restart.stream().anyMatch(text::contains)) {
            return Kind.RESTART;
        }
        if (this.crash.stream().anyMatch(text::contains)) {
            return Kind.CRASH;
        }
        return Kind.OTHER;
    }

    /** The component's text plus its translation keys and fallbacks, lowercase. */
    static String searchable(final Component component) {
        final StringBuilder out = new StringBuilder();
        append(component, out, 0);
        return out.toString().toLowerCase(Locale.ROOT);
    }

    private static void append(final Component component, final StringBuilder out, final int depth) {
        if (depth > 32 || out.length() > 8192) {
            return; // a backend's message is untrusted: bound the work
        }
        if (component instanceof final TextComponent text) {
            out.append(text.content());
        } else if (component instanceof final TranslatableComponent translatable) {
            out.append(' ').append(translatable.key()).append(' ');
            if (translatable.fallback() != null) {
                out.append(translatable.fallback()).append(' ');
            }
            for (final TranslationArgument argument : translatable.arguments()) {
                if (argument.value() instanceof final Component nested) {
                    append(nested, out, depth + 1);
                } else {
                    out.append(argument.value()).append(' ');
                }
            }
        }
        for (final Component child : component.children()) {
            append(child, out, depth + 1);
        }
    }
}
