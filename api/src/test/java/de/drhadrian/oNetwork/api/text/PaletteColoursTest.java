package de.drhadrian.oNetwork.api.text;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.kyori.adventure.text.format.TextColor;
import org.junit.jupiter.api.Test;

/**
 * The chat colours are the o-net website's (dark mode). {@code kit/colours.json} is a copy of the website's
 * {@code src/lib/kit/colours.json}: when the website's colours change, copy the file here and this test says what to change.
 * Shared test: identical in every plugin, apart from the package line.
 */
class PaletteColoursTest {

    @Test
    void paletteIsTheWebsitesDarkMode() throws IOException {
        final String dark = darkMode();
        same(dark, "accent", Palette.PRIMARY, "PRIMARY");
        same(dark, "ink-2", Palette.TEXT, "TEXT");
        same(dark, "ink", Palette.HL, "HL");
        same(dark, "success", Palette.SUCCESS, "SUCCESS");
        same(dark, "error", Palette.ERROR, "ERROR");
        same(dark, "gold", Palette.WARN, "WARN");
        same(dark, "muted", Palette.MUTED, "MUTED");
        // The website has no colour for the " » " in the prefix: it stays the plugins' own.
        assertEquals(0x555555, Palette.SEPARATOR.value());
    }

    private static String darkMode() throws IOException {
        try (InputStream in = PaletteColoursTest.class.getResourceAsStream("/kit/colours.json")) {
            assertNotNull(in, "kit/colours.json is missing from the test resources");
            final String json = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            final Matcher dark = Pattern.compile("\"dark\"\\s*:\\s*\\{([^}]*)\\}").matcher(json);
            assertEquals(true, dark.find(), "colours.json has no dark mode");
            return dark.group(1);
        }
    }

    private static void same(final String dark, final String key, final TextColor actual, final String constant) {
        final Matcher value = Pattern.compile("\"" + Pattern.quote(key) + "\"\\s*:\\s*\"(#[0-9a-fA-F]{6})\"").matcher(dark);
        assertEquals(true, value.find(), "colours.json has no dark \"" + key + "\"");
        assertEquals(value.group(1).toLowerCase(Locale.ROOT), String.format(Locale.ROOT, "#%06x", actual.value()),
            "Palette." + constant + " must be the website's dark \"" + key + "\"");
    }
}
