package de.drhadrian.oNetwork.config;

import de.drhadrian.oNetwork.api.network.GroupInfo;
import de.drhadrian.oNetwork.api.network.Role;
import de.drhadrian.oNetwork.api.network.VersionRule;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

class MainConfigTest {

    private static final Set<String> MODULES = new LinkedHashSet<>(List.of("join", "fallback"));
    private static final Set<String> SERVERS = Set.of("m4u", "lobby", "lobby-2", "events");

    @Test
    void theBundledConfigLoadsWithoutProblems() {
        final YamlValues values = new YamlValues("config.yml", YamlFiles.values(ConfigFile.bundled(MainConfig.class, "config.yml")));
        final MainConfig config = MainConfig.read(values, MODULES, Set.of(), SERVERS);
        assertEquals(List.of(), values.problems());
        assertEquals("Network", config.prefixName());
        assertEquals(Locale.ENGLISH, config.defaultLocale());
        assertEquals(Duration.ofSeconds(5), config.pingInterval());
        assertEquals(Duration.ofMillis(2500), config.pingTimeout());
        assertEquals(Map.of("join", true, "fallback", true), config.modules());
        assertEquals(false, config.pelican().enabled());
        assertEquals(20, config.transferRate());
        assertEquals(true, config.adaptiveRate());
        assertEquals(Duration.ofMinutes(10), config.states().restartTimeout());
        assertEquals(List.of("events", "lobby", "lobby-2", "m4u"), config.groups().all().stream().map(GroupInfo::name).toList(),
            "without groups every server is a group of its own");
    }

    private static MainConfig read(final String yaml, final YamlValues[] out) {
        out[0] = new YamlValues("config.yml", YamlFiles.values(yaml));
        return MainConfig.read(out[0], MODULES, Set.of(), SERVERS);
    }

    @Test
    void groupsAreReadWithVersionsRolesAndNames() {
        final YamlValues[] values = new YamlValues[1];
        final MainConfig config = read("""
            groups:
              lobbies:
                role: hub
                display-name: Lobby
                servers: [lobby, lobby-2]
                versions: [26.1-26.3]
              smp:
                display-name: M4U
                servers: [m4u]
            """, values);
        assertEquals(List.of(), values[0].problems());
        final GroupInfo lobby = config.groups().group("lobbies").orElseThrow();
        assertEquals(Role.HUB, lobby.role());
        assertEquals(List.of("lobby", "lobby-2"), lobby.servers());
        assertEquals(new VersionRule(false, List.of(new VersionRule.Range(775, 777)), "26.1-26.3"), lobby.versions());
        assertEquals(VersionRule.AUTO, config.groups().group("smp").orElseThrow().versions());
        assertEquals(Role.GAME, config.groups().group("smp").orElseThrow().role());
        assertEquals("smp", config.groups().groupOf("m4u").orElseThrow().name());
        assertEquals(List.of("lobbies", "smp", "events"), config.groups().all().stream().map(GroupInfo::name).toList());
    }

    @Test
    void aGroupMayOnlyShareItsNameWithItsOnlyServer() {
        final YamlValues[] values = new YamlValues[1];
        final MainConfig ok = read("""
            groups:
              lobby:
                servers: [lobby]
            """, values);
        assertEquals(List.of(), values[0].problems());
        assertEquals(List.of("lobby"), ok.groups().group("lobby").orElseThrow().servers());
        final MainConfig clash = read("""
            groups:
              lobby:
                servers: [lobby, lobby-2]
              m4u:
                servers: [events]
            """, values);
        assertEquals(List.of("groups.lobby", "groups.m4u"), values[0].problems().stream().map(p -> p.path()).toList());
        // Both groups are skipped; their servers stay groups of their own.
        assertEquals(List.of("lobby"), clash.groups().group("lobby").orElseThrow().servers());
        assertEquals(List.of("m4u"), clash.groups().group("m4u").orElseThrow().servers());
    }

    @Test
    void brokenGroupEntriesAreProblems() {
        final YamlValues[] values = new YamlValues[1];
        final MainConfig config = read("""
            groups:
              Bad Name:
                servers: [m4u]
              empty:
                servers: []
              twice:
                role: boss
                servers: [m4u, ghost]
                versions: [9.9, 26.3]
              again:
                servers: [m4u]
            """, values);
        assertEquals(List.of("groups.Bad Name", "groups.empty.servers", "groups.twice.servers", "groups.twice.role", "groups.twice.versions",
            "groups.again.servers", "groups.again.servers"), values[0].problems().stream().map(p -> p.path()).toList());
        assertEquals(List.of("m4u"), config.groups().group("twice").orElseThrow().servers());
        assertEquals(Role.GAME, config.groups().group("twice").orElseThrow().role());
        assertEquals("26.3", config.groups().group("twice").orElseThrow().versions().text());
    }

    @Test
    void pelicanNeedsHttpsAndValidIds() {
        final YamlValues[] values = new YamlValues[1];
        final MainConfig config = read("""
            pelican:
              enabled: true
              panel-url: http://panel.example.com
              servers:
                m4u: 0f1e2d3c-4b5a-6978-8796-a5b4c3d2e1f0
                lobby: 1a2b3c4d
                ghost: 0f1e2d3c-4b5a-6978-8796-a5b4c3d2e1f0
            """, values);
        assertEquals(List.of("pelican.panel-url", "pelican.servers.lobby", "pelican.servers.ghost"),
            values[0].problems().stream().map(p -> p.path()).toList());
        assertEquals(Map.of("m4u", "0f1e2d3c-4b5a-6978-8796-a5b4c3d2e1f0"), config.pelican().servers(), "only full UUIDs");
        assertEquals(null, config.pelican().panel());
        assertEquals("http://localhost:8080", read("pelican:\n  panel-url: http://localhost:8080\n", values).pelican().panel().toString());
        assertEquals("https://panel.example.com", read("pelican:\n  panel-url: https://panel.example.com\n", values).pelican().panel().toString());
    }

    @Test
    void invalidValuesFallBackToDefaults() {
        final YamlValues values = new YamlValues("config.yml", YamlFiles.values("""
            prefix-name: "  "
            default-locale: german
            server-pings:
              interval: 0s
            modules:
              join:
                enabled: false
              portal:
                enabled: true
            """));
        final MainConfig config = MainConfig.read(values, MODULES, Set.of("fallback"), SERVERS);
        assertEquals("Network", config.prefixName());
        assertEquals(Locale.ENGLISH, config.defaultLocale());
        assertEquals(Duration.ofSeconds(5), config.pingInterval());
        assertEquals(Map.of("join", false, "fallback", true), config.modules());
        assertEquals(List.of("prefix-name", "default-locale", "server-pings.interval", "modules.portal"),
            values.problems().stream().map(p -> p.path()).toList());
    }

    @Test
    void localesWithACountryAreRead() {
        final YamlValues values = new YamlValues("config.yml", YamlFiles.values("default-locale: de_de"));
        assertEquals(Locale.of("de", "DE"), MainConfig.read(values, MODULES, Set.of(), SERVERS).defaultLocale());
    }
}
