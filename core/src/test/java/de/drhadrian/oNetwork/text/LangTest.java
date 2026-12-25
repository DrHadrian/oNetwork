package de.drhadrian.oNetwork.text;

import de.drhadrian.oNetwork.api.text.Msg;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.translation.Argument;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import net.kyori.adventure.translation.GlobalTranslator;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LangTest {

    @TempDir
    Path folder;

    private Lang lang;

    @AfterEach
    void tearDown() {
        if (this.lang != null) {
            this.lang.unload();
        }
    }

    private Lang load() {
        this.lang = new Lang(this.folder, LoggerFactory.getLogger("test"));
        this.lang.load("Network");
        return this.lang;
    }

    private static String plain(final Component component, final Locale locale) {
        return PlainTextComponentSerializer.plainText().serialize(GlobalTranslator.render(component, locale));
    }

    @Test
    void theBundledFilesAreCopiedAndRenderPerLanguage() {
        final Lang loaded = this.load();
        assertTrue(Files.exists(this.folder.resolve("lang/en.yml")));
        assertTrue(Files.exists(this.folder.resolve("lang/de.yml")));
        assertEquals(List.of(), loaded.problems());
        assertEquals(List.of(Locale.GERMAN, Locale.ENGLISH), loaded.locales());
        final Component message = Msg.of("onetwork.fallback.moved-restart",
            Argument.component("server", Component.text("M4U")), Argument.component("target", Component.text("Lobby")));
        assertEquals("Network » M4U is restarting. You're in the Lobby for now.", plain(message, Locale.ENGLISH));
        assertEquals("Network » M4U startet neu. Du bist vorerst in der Lobby.", plain(message, Locale.GERMAN));
        assertEquals("Network » M4U is restarting. You're in the Lobby for now.", plain(message, Locale.FRENCH), "other languages get English");
    }

    @Test
    void missingKeysAreAddedAndTheAdminsTextStays() throws Exception {
        this.load().unload();
        final Path de = this.folder.resolve("lang/de.yml");
        final String edited = Files.readString(de, StandardCharsets.UTF_8)
            .replace("    reloaded: \"<prefix><success>Konfiguration und Sprachdateien neu geladen.\"\n", "")
            .replace("Dazu hast du keine Berechtigung.", "Das darfst du nicht.");
        Files.writeString(de, edited, StandardCharsets.UTF_8);
        final Lang loaded = this.load();
        assertEquals(1, loaded.problems().size(), loaded.problems().toString());
        assertTrue(loaded.problems().getFirst().contains("onetwork.common.reloaded"));
        final String after = Files.readString(de, StandardCharsets.UTF_8);
        assertTrue(after.contains("Das darfst du nicht."));
        assertTrue(after.contains("Konfiguration und Sprachdateien neu geladen."));
        assertEquals("Network » Das darfst du nicht.", plain(Msg.of("onetwork.common.no-permission"), Locale.GERMAN));
    }

    @Test
    void invalidValuesAreReplacedByTheDefault() throws Exception {
        this.load().unload();
        final Path en = this.folder.resolve("lang/en.yml");
        Files.writeString(en, Files.readString(en, StandardCharsets.UTF_8)
            .replace("<prefix><error>You don't have permission to do that.", "<prefix><nonsense>No."), StandardCharsets.UTF_8);
        final Lang loaded = this.load();
        assertEquals(1, loaded.problems().size(), loaded.problems().toString());
        assertTrue(loaded.problems().getFirst().contains("unknown tag <nonsense>"));
        assertEquals("Network » You don't have permission to do that.", plain(Msg.of("onetwork.common.no-permission"), Locale.ENGLISH));
    }

    @Test
    void anUnreadableFileIsLeftAloneAndTheBundledTextIsUsed() throws Exception {
        this.load().unload();
        final Path de = this.folder.resolve("lang/de.yml");
        Files.writeString(de, "onetwork: [broken\n", StandardCharsets.UTF_8);
        final Lang loaded = this.load();
        assertTrue(loaded.problems().getFirst().contains("can't be read"));
        assertEquals("onetwork: [broken\n", Files.readString(de, StandardCharsets.UTF_8));
        assertEquals("Network » Dazu hast du keine Berechtigung.", plain(Msg.of("onetwork.common.no-permission"), Locale.GERMAN));
    }

    @Test
    void theKeyItselfShowsOnceTheStoreIsRemoved() {
        this.load().unload();
        assertEquals("onetwork.common.no-permission", plain(Msg.of("onetwork.common.no-permission"), Locale.ENGLISH));
    }

    @Test
    void argumentsOfAMessageAreNotUnknownTags() {
        assertEquals(null, Lang.invalidReason(Lang.miniMessage("Network"), "<prefix>Hi <player>.", "<prefix>Hello <player>."));
        assertTrue(Lang.invalidReason(Lang.miniMessage("Network"), "<prefix>Hi <other>.", "<prefix>Hello <player>.").contains("<other>"));
    }
}
