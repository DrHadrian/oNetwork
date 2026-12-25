package de.drhadrian.oNetwork.config;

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

    @Test
    void theBundledConfigLoadsWithoutProblems() {
        final YamlValues values = new YamlValues("config.yml", YamlFiles.values(ConfigFile.bundled(MainConfig.class, "config.yml")));
        final MainConfig config = MainConfig.read(values, MODULES, Set.of());
        assertEquals(List.of(), values.problems());
        assertEquals("Network", config.prefixName());
        assertEquals(Locale.ENGLISH, config.defaultLocale());
        assertEquals(Duration.ofSeconds(5), config.pingInterval());
        assertEquals(Duration.ofMillis(2500), config.pingTimeout());
        assertEquals(Map.of("join", true, "fallback", true), config.modules());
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
        final MainConfig config = MainConfig.read(values, MODULES, Set.of("fallback"));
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
        assertEquals(Locale.of("de", "DE"), MainConfig.read(values, MODULES, Set.of()).defaultLocale());
    }
}
