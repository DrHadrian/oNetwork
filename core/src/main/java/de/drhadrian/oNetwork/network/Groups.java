package de.drhadrian.oNetwork.network;

import de.drhadrian.oNetwork.api.config.ModuleConfig;
import de.drhadrian.oNetwork.api.network.GroupInfo;
import de.drhadrian.oNetwork.api.network.Role;
import de.drhadrian.oNetwork.api.network.VersionRule;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * The groups of the main config, plus one implicit group for every server that is in no group, read once per (re)load; immutable afterwards, so any thread may read it.
 *
 * <p>Name rules (plan review C8): group names are lowercase ids; a group may have the same name as a server
 * only if that server is its only member ({@code lobby} = server {@code lobby}); any other clash between a
 * group and a server name is a config problem and the group is skipped. A server listed in two groups stays
 * in the first and is a problem in the second.
 */
public final class Groups {

    private static final Pattern NAME = Pattern.compile("[a-z0-9][a-z0-9_-]{0,31}");

    private final Map<String, GroupInfo> byName;
    private final Map<String, GroupInfo> byServer;
    private final List<String> order;

    private Groups(final Map<String, GroupInfo> byName) {
        this.byName = Map.copyOf(byName);
        final Map<String, GroupInfo> servers = new LinkedHashMap<>();
        for (final GroupInfo group : byName.values()) {
            for (final String server : group.servers()) {
                servers.putIfAbsent(server, group);
            }
        }
        this.byServer = Map.copyOf(servers);
        this.order = List.copyOf(byName.keySet());
    }

    public static Groups empty() {
        return new Groups(Map.of());
    }

    /**
     * @param section    the {@code groups} section of config.yml
     * @param registered the server names Velocity knows
     * @param versions   version name ("26.3") → protocol number, empty if unknown
     */
    public static Groups read(final ModuleConfig section, final Set<String> registered, final Function<String, OptionalInt> versions) {
        final Map<String, GroupInfo> groups = new LinkedHashMap<>();
        final Map<String, String> owner = new LinkedHashMap<>();
        for (final String name : section.keys("")) {
            if (!NAME.matcher(name).matches()) {
                section.problem(name, name, "is not a valid group name (lowercase letters, digits, - and _, at most 32)", "nothing (group skipped)");
                continue;
            }
            final ModuleConfig entry = section.section(name);
            final List<String> servers = new ArrayList<>();
            for (final String server : entry.strings("servers", List.of())) {
                final String clean = server.strip();
                if (clean.isEmpty()) {
                    continue;
                }
                if (!registered.contains(clean)) {
                    entry.problem("servers", clean, "is not a server in velocity.toml", "left out");
                    continue;
                }
                final String taken = owner.get(clean);
                if (taken != null) {
                    entry.problem("servers", clean, "is already in group " + taken, "it stays in " + taken);
                    continue;
                }
                if (!servers.contains(clean)) {
                    servers.add(clean);
                }
            }
            if (servers.isEmpty()) {
                entry.problem("servers", "[]", "has no servers", "nothing (group skipped)");
                continue;
            }
            if (registered.contains(name) && !(servers.size() == 1 && servers.getFirst().equals(name))) {
                section.problem(name, name, "has the name of server " + name + ", which is only allowed when that server is its only member",
                    "nothing (group skipped)");
                continue;
            }
            final Role role = role(entry);
            String display = entry.string("display-name", name).strip();
            if (display.isEmpty() || display.length() > 32) {
                entry.problem("display-name", display, "must be 1 to 32 characters", name);
                display = name;
            }
            final VersionRule rule = versions(entry, versions);
            servers.forEach(server -> owner.put(server, name));
            groups.put(name, new GroupInfo(name, role, display, servers, rule));
        }
        // Every server in no group is a group of its own (same name, role game, versions auto), so
        // modules and the bridge can always work with groups.
        for (final String server : new java.util.TreeSet<>(registered)) {
            if (!owner.containsKey(server) && !groups.containsKey(server)) {
                groups.put(server, new GroupInfo(server, Role.GAME, server, List.of(server), VersionRule.AUTO));
            }
        }
        return new Groups(groups);
    }

    private static Role role(final ModuleConfig entry) {
        final String text = entry.string("role", "game").strip().toUpperCase(Locale.ROOT);
        try {
            return Role.valueOf(text);
        } catch (final IllegalArgumentException e) {
            entry.problem("role", text.toLowerCase(Locale.ROOT), "must be hub, game or event", "game");
            return Role.GAME;
        }
    }

    /** {@code auto}, a single version ("26.3"), a range ("26.1-26.3") or a list of those. */
    static VersionRule versions(final ModuleConfig entry, final Function<String, OptionalInt> versions) {
        final List<String> texts = entry.strings("versions", List.of("auto"));
        if (texts.size() == 1 && texts.getFirst().strip().equalsIgnoreCase("auto")) {
            return VersionRule.AUTO;
        }
        final List<VersionRule.Range> ranges = new ArrayList<>();
        final List<String> shown = new ArrayList<>();
        for (final String raw : texts) {
            final String text = raw.strip();
            final VersionRule.Range range = range(text, versions);
            if (range == null) {
                entry.problem("versions", text, "is not a known Minecraft version or range (like 26.3 or 26.1-26.3)", "left out");
                continue;
            }
            ranges.add(range);
            shown.add(text);
        }
        if (ranges.isEmpty()) {
            entry.problem("versions", String.join(", ", texts), "has no usable version", "auto");
            return VersionRule.AUTO;
        }
        return new VersionRule(false, ranges, String.join(", ", shown));
    }

    private static VersionRule.@Nullable Range range(final String text, final Function<String, OptionalInt> versions) {
        final int dash = text.indexOf('-');
        if (dash < 0) {
            final OptionalInt protocol = versions.apply(text);
            return protocol.isPresent() ? new VersionRule.Range(protocol.getAsInt(), protocol.getAsInt()) : null;
        }
        final OptionalInt from = versions.apply(text.substring(0, dash).strip());
        final OptionalInt to = versions.apply(text.substring(dash + 1).strip());
        if (from.isEmpty() || to.isEmpty() || from.getAsInt() > to.getAsInt()) {
            return null;
        }
        return new VersionRule.Range(from.getAsInt(), to.getAsInt());
    }

    public List<GroupInfo> all() {
        final List<GroupInfo> result = new ArrayList<>(this.order.size());
        this.order.forEach(name -> result.add(this.byName.get(name)));
        return result;
    }

    public Optional<GroupInfo> group(final String name) {
        return Optional.ofNullable(this.byName.get(name));
    }

    public Optional<GroupInfo> groupOf(final String server) {
        return Optional.ofNullable(this.byServer.get(server));
    }

    /** Every server that is in a group. */
    public Set<String> groupedServers() {
        return this.byServer.keySet();
    }
}
