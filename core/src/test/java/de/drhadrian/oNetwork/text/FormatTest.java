package de.drhadrian.oNetwork.text;

import de.drhadrian.oNetwork.api.text.Format;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import net.kyori.adventure.translation.GlobalTranslator;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.time.Duration;
import java.time.ZoneOffset;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Values are formatted for the viewer's language (Paper skill §7), in English and German. */
class FormatTest {

    @TempDir
    Path folder;

    private Lang lang;
    private final Format format = new Format(Lang.NAMESPACE, ZoneOffset.UTC);

    @BeforeEach
    void setUp() {
        this.lang = new Lang(this.folder, LoggerFactory.getLogger("test"));
        this.lang.load("Network");
    }

    @AfterEach
    void tearDown() {
        this.lang.unload();
    }

    private static String plain(final Component component, final Locale locale) {
        return PlainTextComponentSerializer.plainText().serialize(GlobalTranslator.render(component, locale));
    }

    @Test
    void integersUseTheLocalesGrouping() {
        assertEquals("1,234", plain(this.format.integer(1234, Locale.ENGLISH), Locale.ENGLISH));
        assertEquals("1.234", plain(this.format.integer(1234, Locale.GERMAN), Locale.GERMAN));
    }

    @Test
    void durationsShowTheTwoLargestUnits() {
        final Duration duration = Duration.ofHours(2).plusMinutes(5).plusSeconds(9);
        assertEquals("2h 5m", plain(this.format.duration(duration, Locale.ENGLISH), Locale.ENGLISH));
        assertEquals("2 Std. 5 Min.", plain(this.format.duration(duration, Locale.GERMAN), Locale.GERMAN));
        assertEquals("0s", plain(this.format.duration(Duration.ofMillis(300), Locale.ENGLISH), Locale.ENGLISH));
        assertEquals("1d 1s", plain(this.format.duration(Duration.ofDays(1).plusSeconds(1), Locale.ENGLISH), Locale.ENGLISH));
    }
}
