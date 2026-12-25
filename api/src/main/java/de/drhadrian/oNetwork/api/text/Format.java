package de.drhadrian.oNetwork.api.text;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.JoinConfiguration;
import net.kyori.adventure.text.minimessage.translation.Argument;

import java.text.NumberFormat;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.FormatStyle;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Formats values for one viewer's locale (Paper skill §7). Numbers and dates are formatted here; units
 * are translatable {@code onetwork.format.*} components, so the client language decides them.
 */
public final class Format {

    private static final long[] UNIT_SECONDS = {86_400, 3_600, 60, 1};
    private static final String[] UNIT_KEYS = {"day", "hour", "minute", "second"};

    private final String keyPrefix;
    private final ZoneId zone;

    /**
     * @param namespace the lang namespace ({@code onetwork})
     * @param zone      time zone for dates
     */
    public Format(final String namespace, final ZoneId zone) {
        this.keyPrefix = namespace + ".format.";
        this.zone = zone;
    }

    public Component integer(final long value, final Locale locale) {
        return Component.text(NumberFormat.getIntegerInstance(locale).format(value));
    }

    /** At most two decimals. */
    public Component decimal(final double value, final Locale locale) {
        final NumberFormat format = NumberFormat.getNumberInstance(locale);
        format.setMaximumFractionDigits(2);
        return Component.text(format.format(value));
    }

    /** @param ratio 0.45 for 45 % */
    public Component percent(final double ratio, final Locale locale) {
        return Component.text(NumberFormat.getPercentInstance(locale).format(ratio));
    }

    /** The two largest non-zero units ("2h 5m"); under one second shows zero seconds. */
    public Component duration(final Duration duration, final Locale locale) {
        long rest = Math.max(0, duration.toSeconds());
        final List<Component> parts = new ArrayList<>(2);
        for (int i = 0; i < UNIT_SECONDS.length && parts.size() < 2; i++) {
            final long value = rest / UNIT_SECONDS[i];
            rest %= UNIT_SECONDS[i];
            if (value > 0) {
                parts.add(this.unit(UNIT_KEYS[i], value, locale));
            }
        }
        if (parts.isEmpty()) {
            return this.unit("second", 0, locale);
        }
        return Component.join(JoinConfiguration.spaces(), parts);
    }

    private Component unit(final String unit, final long value, final Locale locale) {
        return Component.translatable(this.keyPrefix + unit, Argument.component("value", this.integer(value, locale)));
    }

    public Component date(final Instant instant, final Locale locale) {
        return Component.text(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale).withZone(this.zone).format(instant));
    }

    /** Date plus time of day. */
    public Component dateTime(final Instant instant, final Locale locale) {
        return Component.text(DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
            .withLocale(locale).withZone(this.zone).format(instant));
    }
}
