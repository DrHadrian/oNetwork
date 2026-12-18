package de.drhadrian.oNetwork.module.fallback;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;

class KickClassifierTest {

    private static final KickClassifier DEFAULTS = new KickClassifier(FallbackSettings.DEFAULT_RESTART, FallbackSettings.DEFAULT_CRASH, true);

    private static KickClassifier.Kind classify(final Component reason) {
        return DEFAULTS.classify(Optional.of(reason));
    }

    @Test
    void paperAndFoliaStoppingIsARestart() {
        assertEquals(KickClassifier.Kind.RESTART, classify(Component.translatable("multiplayer.disconnect.server_shutdown")));
        assertEquals(KickClassifier.Kind.RESTART, classify(Component.text("Server closed")));
        assertEquals(KickClassifier.Kind.RESTART, classify(Component.text("Server is restarting", NamedTextColor.RED)));
        assertEquals(KickClassifier.Kind.RESTART, classify(Component.text("").append(Component.text("SERVER CLOSED"))));
    }

    @Test
    void aLostConnectionIsACrash() {
        assertEquals(KickClassifier.Kind.CRASH, DEFAULTS.classify(Optional.empty()));
        assertEquals(KickClassifier.Kind.CRASH, classify(Component.translatable("velocity.error.internal-server-connection-error")));
        assertEquals(KickClassifier.Kind.CRASH, classify(Component.translatable("disconnect.timeout")));
        assertEquals(KickClassifier.Kind.OTHER, new KickClassifier(List.of(), List.of(), false).classify(Optional.empty()),
            "with lost-connection-is-crash off, an empty kick is passed through");
    }

    @Test
    void realKicksArePassedThrough() {
        assertEquals(KickClassifier.Kind.OTHER, classify(Component.text("You are banned from this server: griefing")));
        assertEquals(KickClassifier.Kind.OTHER, classify(Component.translatable("multiplayer.disconnect.banned")));
        assertEquals(KickClassifier.Kind.OTHER, classify(Component.text("Kicked by an operator")));
        assertEquals(KickClassifier.Kind.OTHER, classify(Component.translatable("multiplayer.disconnect.not_whitelisted")));
        assertEquals(KickClassifier.Kind.OTHER, classify(Component.empty()));
    }

    @Test
    void entriesIgnoreMiniMessageTagsAndCase() {
        final KickClassifier classifier = new KickClassifier(List.of("<red>Maintenance</red> restart"), List.of(), false);
        assertEquals(KickClassifier.Kind.RESTART, classifier.classify(Optional.of(Component.text("Planned MAINTENANCE RESTART at 4am"))));
    }

    @Test
    void translationArgumentsAndFallbacksAreSearched() {
        final Component nested = Component.translatable("some.key", "Server is restarting", Component.text("x"));
        assertEquals(KickClassifier.Kind.RESTART, classify(nested));
        final Component argument = Component.translatable("other.key", Component.text("server closed"));
        assertEquals(KickClassifier.Kind.RESTART, classify(argument));
    }

    @Test
    void aHugeOrDeepMessageIsBounded() {
        Component deep = Component.text("Server closed");
        for (int i = 0; i < 1000; i++) {
            deep = Component.text("").append(deep);
        }
        // Too deep to reach the text: treated as a real kick, and no stack overflow.
        assertEquals(KickClassifier.Kind.OTHER, classify(deep));
        final String searchable = KickClassifier.searchable(Component.text("x".repeat(20_000)).append(Component.text(" server closed")));
        assertEquals(20_000, searchable.length(), "text after the limit isn't read");
    }
}
