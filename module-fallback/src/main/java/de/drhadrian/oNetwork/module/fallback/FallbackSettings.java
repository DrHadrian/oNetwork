package de.drhadrian.oNetwork.module.fallback;

import de.drhadrian.oNetwork.api.config.ModuleConfig;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The fallback module's config, read once per enable.
 *
 * @param chains               server → where its players go, in order
 * @param defaultChain         for servers without their own chain
 * @param restartReasons       kick texts/keys that mean a planned stop or restart
 * @param crashReasons         kick texts/keys that mean a lost connection
 * @param lostConnectionIsCrash a kick without any message counts as a crash
 * @param title                the title shown on a move
 * @param displayNames         server → the name players see
 */
public record FallbackSettings(Map<String, List<String>> chains, List<String> defaultChain, List<String> restartReasons,
                               List<String> crashReasons, boolean lostConnectionIsCrash, TitleSettings title,
                               Map<String, String> displayNames) {

    /** The title shown when a player is moved. */
    public record TitleSettings(boolean enabled, Duration fadeIn, Duration stay, Duration fadeOut) {
    }

    static final List<String> DEFAULT_RESTART = List.of("multiplayer.disconnect.server_shutdown", "Server closed", "Server is restarting");
    static final List<String> DEFAULT_CRASH = List.of("velocity.error.internal-server-connection-error", "disconnect.timeout", "Timed out");

    public FallbackSettings {
        chains = Map.copyOf(chains);
        defaultChain = List.copyOf(defaultChain);
        restartReasons = List.copyOf(restartReasons);
        crashReasons = List.copyOf(crashReasons);
        displayNames = Map.copyOf(displayNames);
    }

    /** Reads the settings; invalid entries are recorded as config problems and replaced by defaults or left out. */
    public static FallbackSettings read(final ModuleConfig config) {
        final Map<String, List<String>> chains = new LinkedHashMap<>();
        final ModuleConfig chainSection = config.section("chains");
        for (final String server : chainSection.keys("")) {
            chains.put(server, cleaned(chainSection.strings(server, List.of())));
        }
        final List<String> defaultChain = cleaned(config.strings("default-chain", List.of("lobby")));
        final List<String> restart = cleaned(config.strings("restart-reasons", DEFAULT_RESTART));
        final List<String> crash = cleaned(config.strings("crash-reasons", DEFAULT_CRASH));
        final boolean lostConnection = config.bool("lost-connection-is-crash", true);
        final TitleSettings title = new TitleSettings(
            config.bool("title.enabled", true),
            config.duration("title.fade-in", Duration.ofMillis(250), Duration.ZERO, Duration.ofSeconds(10)),
            config.duration("title.stay", Duration.ofSeconds(3), Duration.ofMillis(500), Duration.ofSeconds(30)),
            config.duration("title.fade-out", Duration.ofMillis(750), Duration.ZERO, Duration.ofSeconds(10)));
        final Map<String, String> names = new LinkedHashMap<>();
        final ModuleConfig nameSection = config.section("display-names");
        for (final String server : nameSection.keys("")) {
            final String name = nameSection.string(server, server).strip();
            if (name.isEmpty() || name.length() > 32) {
                nameSection.problem(server, name, "must be 1 to 32 characters", server);
                continue;
            }
            names.put(server, name);
        }
        return new FallbackSettings(chains, defaultChain, restart, crash, lostConnection, title, names);
    }

    private static List<String> cleaned(final List<String> values) {
        return values.stream().map(String::strip).filter(value -> !value.isEmpty()).distinct().toList();
    }

    /** Where players of {@code server} go, in order. */
    public List<String> chainFor(final String server) {
        return this.chains.getOrDefault(server, this.defaultChain);
    }

    /** The name players see for {@code server}. */
    public String displayName(final String server) {
        return this.displayNames.getOrDefault(server, server);
    }

    /** Every server the chains name, as keys or as fallbacks. */
    public Set<String> servers() {
        final Set<String> all = new LinkedHashSet<>(this.chains.keySet());
        this.chains.values().forEach(all::addAll);
        all.addAll(this.defaultChain);
        return all;
    }

    /** Every server players can be moved to. */
    public Set<String> fallbackServers() {
        final Set<String> all = new LinkedHashSet<>(this.defaultChain);
        this.chains.values().forEach(all::addAll);
        return all;
    }
}
