package de.drhadrian.oNetwork.module.fallback;

import de.drhadrian.oNetwork.api.config.ModuleConfig;

import org.jspecify.annotations.Nullable;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The fallback module's config, read once per enable.
 *
 * @param chains               group (or server) → where its players go, in order (groups or servers)
 * @param defaultChain         for groups without their own chain
 * @param restartReasons       kick texts/keys that mean a planned stop or restart
 * @param crashReasons         kick texts/keys that mean a lost connection
 * @param lostConnectionIsCrash a kick without any message counts as a crash
 * @param title                the title shown on a move
 * @param earlyMove            move players before an announced restart ends (null: off)
 * @param returnOffer          offer moved players a way back (null: off)
 * @param actionBar            show moved players their server's state in the action bar
 */
public record FallbackSettings(Map<String, List<String>> chains, List<String> defaultChain, List<String> restartReasons,
                               List<String> crashReasons, boolean lostConnectionIsCrash, TitleSettings title,
                               @Nullable Duration earlyMove, @Nullable Duration returnOffer, boolean actionBar) {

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
        final Duration lead = config.duration("early-move.lead", Duration.ofSeconds(10), Duration.ofSeconds(1), Duration.ofMinutes(5));
        final Duration valid = config.duration("return.valid-for", Duration.ofMinutes(10), Duration.ofMinutes(1), Duration.ofHours(6));
        return new FallbackSettings(chains, defaultChain, restart, crash, lostConnection, title,
            config.bool("early-move.enabled", true) ? lead : null, config.bool("return.enabled", true) ? valid : null,
            config.bool("action-bar", true));
    }

    private static List<String> cleaned(final List<String> values) {
        return values.stream().map(String::strip).filter(value -> !value.isEmpty()).distinct().toList();
    }

    /**
     * Where players of {@code server} go, in order: the chain of the server's group, or of the server's
     * own name, or the default chain.
     */
    public List<String> chainFor(final String server, final @Nullable String group) {
        if (group != null && this.chains.containsKey(group)) {
            return this.chains.get(group);
        }
        return this.chains.getOrDefault(server, this.defaultChain);
    }

    /** Every name the chains use, as keys or as fallbacks. */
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
