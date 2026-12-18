package de.drhadrian.oNetwork.module.join;

import de.drhadrian.oNetwork.api.config.ModuleConfig;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * The join module's config, read once per enable.
 *
 * @param targets     where players land, first usable wins
 * @param lastResort  used when no target can be used (empty: none)
 * @param forcedHosts hostname (lowercase, no port) → its own targets, tried before {@link #targets}
 */
public record JoinSettings(List<Target> targets, String lastResort, Map<String, List<Target>> forcedHosts) {

    /**
     * One place a player can land.
     *
     * @param server          Velocity server name
     * @param permission      only players with it get this target; empty: everyone
     * @param whenUnavailable also used when the last ping found the server down or full
     */
    public record Target(String server, String permission, boolean whenUnavailable) {
    }

    public JoinSettings {
        targets = List.copyOf(targets);
        forcedHosts = Map.copyOf(forcedHosts);
    }

    /** Reads the settings; invalid entries are recorded as config problems and left out. */
    public static JoinSettings read(final ModuleConfig config) {
        final List<Target> targets = readTargets(config, "targets");
        if (targets.isEmpty()) {
            config.problem("targets", "[]", "has no usable target", "Velocity's own choice for every player");
        }
        final String lastResort = config.string("last-resort", "").strip();
        final Map<String, List<Target>> hosts = new LinkedHashMap<>();
        final ModuleConfig section = config.section("forced-hosts");
        for (final String host : section.keys("")) {
            final String normalized = normalizeHost(host);
            if (normalized == null) {
                config.problem("forced-hosts." + host, host, "is not a hostname", "nothing (ignored)");
                continue;
            }
            final List<Target> hostTargets = readTargets(section, host);
            if (hostTargets.isEmpty()) {
                config.problem("forced-hosts." + host, "[]", "has no usable target", "the normal targets");
                continue;
            }
            hosts.put(normalized, hostTargets);
        }
        return new JoinSettings(targets, lastResort, hosts);
    }

    private static List<Target> readTargets(final ModuleConfig config, final String path) {
        final List<Target> result = new ArrayList<>();
        final List<ModuleConfig> entries = config.sections(path);
        for (int i = 0; i < entries.size(); i++) {
            final ModuleConfig entry = entries.get(i);
            final String server = entry.string("server", "").strip();
            if (server.isEmpty()) {
                entry.problem("server", "", "is missing", "nothing (this target is skipped)");
                continue;
            }
            result.add(new Target(server, entry.string("permission", "").strip(), entry.bool("when-unavailable", false)));
        }
        return result;
    }

    /** A hostname as players type it, lowercase, without a port or trailing dot; null if it isn't one. */
    public static @Nullable String normalizeHost(final @Nullable String host) {
        if (host == null) {
            return null;
        }
        String value = host.strip().toLowerCase(Locale.ROOT);
        final int colon = value.lastIndexOf(':');
        if (colon > 0 && value.indexOf(':') == colon) {
            value = value.substring(0, colon);
        }
        while (value.endsWith(".")) {
            value = value.substring(0, value.length() - 1);
        }
        return value.isEmpty() || !value.matches("[a-z0-9.-]+") ? null : value;
    }

    /** Every server name the settings use (for pings and the servers check). */
    public Set<String> servers() {
        final Set<String> all = new LinkedHashSet<>();
        this.targets.forEach(target -> all.add(target.server()));
        if (!this.lastResort.isEmpty()) {
            all.add(this.lastResort);
        }
        this.forcedHosts.values().forEach(list -> list.forEach(target -> all.add(target.server())));
        return all;
    }
}
