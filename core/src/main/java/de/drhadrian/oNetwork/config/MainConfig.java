package de.drhadrian.oNetwork.config;

import de.drhadrian.oNetwork.network.Groups;
import de.drhadrian.oNetwork.network.Versions;
import de.drhadrian.oNetwork.pelican.PelicanClient;
import de.drhadrian.oNetwork.state.ServerStates;

import java.net.URI;
import java.net.URISyntaxException;
import java.time.Duration;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The main {@code config.yml}: prefix, default language, server pings, groups, server-state timings,
 * Pelican, transfers, the MOTD line and which modules are on.
 *
 * @param prefixName    name in the chat prefix ("Network")
 * @param defaultLocale language for players whose client language isn't known yet
 * @param pingInterval  how often watched servers are pinged
 * @param pingTimeout   how long a ping may take before the server counts as down
 * @param modules       module id → enabled, as written in the file
 * @param values        the file's values and problems
 */
public record MainConfig(String prefixName, Locale defaultLocale, Duration pingInterval, Duration pingTimeout,
                         Map<String, Boolean> modules, Groups groups, ServerStates.Settings states, PelicanClient.Settings pelican,
                         int transferRate, boolean adaptiveRate, boolean motdLine, YamlValues values) {

    /** The file name in the plugin folder. */
    public static final String FILE = "config.yml";

    private static final Pattern LOCALE = Pattern.compile("([a-z]{2,3})(?:[_-]([A-Za-z]{2}))?");

    /** Reads the values of {@code config.yml}; invalid values are recorded in {@code values} and replaced by defaults. */
    public static MainConfig read(final YamlValues values, final Set<String> moduleIds, final Set<String> defaultOn, final Set<String> registered) {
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
        final Groups groups = Groups.read(values.section("groups"), registered, Versions::protocol);
        final ServerStates.Settings states = new ServerStates.Settings(
            values.duration("server-states.restart-grace", Duration.ofMinutes(2), Duration.ofSeconds(30), Duration.ofHours(1)),
            values.duration("server-states.restart-timeout", Duration.ofMinutes(10), Duration.ofMinutes(1), Duration.ofHours(6)),
            timeout, ServerStates.Settings.DEFAULTS.pelicanFresh());
        final PelicanClient.Settings pelican = pelican(values, registered);
        final int rate = values.integer("transfers.players-per-second", 20, 1, 500);
        final boolean adaptive = values.bool("transfers.adaptive", true);
        final boolean motd = values.bool("motd.state-line", true);
        return new MainConfig(prefix, locale, interval, timeout, Map.copyOf(modules), groups, states, pelican, rate, adaptive, motd, values);
    }

    /** Pelican's client API finds a server by its UUID ({@code /servers/{server:uuid}}). */
    private static final Pattern PELICAN_ID = Pattern.compile("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");

    private static PelicanClient.Settings pelican(final YamlValues values, final Set<String> registered) {
        final boolean enabled = values.bool("pelican.enabled", false);
        final String url = values.string("pelican.panel-url", "").strip();
        URI panel = null;
        if (!url.isEmpty()) {
            try {
                final URI parsed = new URI(url);
                final String scheme = parsed.getScheme() == null ? "" : parsed.getScheme().toLowerCase(Locale.ROOT);
                final String host = parsed.getHost() == null ? "" : parsed.getHost().toLowerCase(Locale.ROOT);
                final boolean local = host.equals("localhost") || host.equals("127.0.0.1") || host.equals("[::1]") || host.equals("::1");
                if (parsed.getHost() == null || parsed.getRawQuery() != null || parsed.getRawUserInfo() != null) {
                    values.problem("pelican.panel-url", url, "must be the panel's address, like https://panel.example.com", "none");
                } else if (scheme.equals("https") || scheme.equals("http") && local) {
                    panel = parsed;
                } else {
                    values.problem("pelican.panel-url", url, "must use https:// (http:// only for localhost)", "none");
                }
            } catch (final URISyntaxException e) {
                values.problem("pelican.panel-url", url, "is not a valid address", "none");
            }
        }
        final Duration poll = values.duration("pelican.poll-interval", Duration.ofSeconds(5), Duration.ofSeconds(2), Duration.ofMinutes(5));
        final Duration timeout = values.duration("pelican.timeout", Duration.ofSeconds(5), Duration.ofSeconds(1), Duration.ofSeconds(30));
        final Map<String, String> servers = new java.util.LinkedHashMap<>();
        for (final String server : values.keys("pelican.servers")) {
            final String id = values.string("pelican.servers." + server, "").strip();
            if (!registered.contains(server)) {
                values.problem("pelican.servers." + server, id, "maps a server that isn't in velocity.toml", "left out");
            } else if (!PELICAN_ID.matcher(id).matches()) {
                values.problem("pelican.servers." + server, id, "is not a Pelican server UUID (the full UUID from the panel, like 0f1e2d3c-…)", "left out");
            } else {
                servers.put(server, id);
            }
        }
        return new PelicanClient.Settings(enabled, panel, poll, timeout, servers);
    }
}
