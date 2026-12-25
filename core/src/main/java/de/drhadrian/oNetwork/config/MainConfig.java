package de.drhadrian.oNetwork.config;

import java.time.Duration;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The main {@code config.yml}: prefix, default language, server pings, which modules are on.
 *
 * @param prefixName    name in the chat prefix ("Network")
 * @param defaultLocale language for players whose client language isn't known yet
 * @param pingInterval  how often watched servers are pinged
 * @param pingTimeout   how long a ping may take before the server counts as down
 * @param modules       module id → enabled, as written in the file
 * @param values        the file's values and problems
 */
public record MainConfig(String prefixName, Locale defaultLocale, Duration pingInterval, Duration pingTimeout,
                         Map<String, Boolean> modules, YamlValues values) {

    /** The file name in the plugin folder. */
    public static final String FILE = "config.yml";

    private static final Pattern LOCALE = Pattern.compile("([a-z]{2,3})(?:[_-]([A-Za-z]{2}))?");

    /** Reads the values of {@code config.yml}; invalid values are recorded in {@code values} and replaced by defaults. */
    public static MainConfig read(final YamlValues values, final Set<String> moduleIds, final Set<String> defaultOn) {
        String prefix = values.string("prefix-name", "Network").strip();
        if (prefix.isEmpty() || prefix.length() > 32) {
            values.problem("prefix-name", prefix, "must be 1 to 32 characters", "Network");
            prefix = "Network";
        }
        final String localeText = values.string("default-locale", "en");
        Locale locale = Locale.ENGLISH;
        final var matcher = LOCALE.matcher(localeText);
        if (matcher.matches()) {
            locale = matcher.group(2) == null ? Locale.of(matcher.group(1)) : Locale.of(matcher.group(1), matcher.group(2).toUpperCase(Locale.ROOT));
        } else {
            values.problem("default-locale", localeText, "is not a language code like en, de or de_DE", "en");
        }
        final Duration interval = values.duration("server-pings.interval", Duration.ofSeconds(5), Duration.ofSeconds(1), Duration.ofMinutes(5));
        final Duration timeout = values.duration("server-pings.timeout", Duration.ofMillis(2500), Duration.ofMillis(100), Duration.ofSeconds(30));
        final Map<String, Boolean> modules = new java.util.LinkedHashMap<>();
        for (final String id : moduleIds) {
            modules.put(id, values.bool("modules." + id + ".enabled", defaultOn.contains(id)));
        }
        for (final String key : values.keys("modules")) {
            if (!moduleIds.contains(key)) {
                values.problem("modules." + key, "", "is not a module of this oNetwork version", "nothing (ignored)");
            }
        }
        return new MainConfig(prefix, locale, interval, timeout, Map.copyOf(modules), values);
    }
}
