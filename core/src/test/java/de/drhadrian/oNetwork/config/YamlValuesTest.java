package de.drhadrian.oNetwork.config;

import de.drhadrian.oNetwork.api.config.ModuleConfig;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class YamlValuesTest {

    private static YamlValues of(final String yaml) {
        return new YamlValues("test.yml", YamlFiles.values(yaml));
    }

    @Test
    void validValuesAreReadWithoutProblems() {
        final YamlValues values = of("""
            name: Network
            count: 5
            enabled: true
            wait: 1500ms
            list: [a, b]
            single: c
            section:
              key: value
            """);
        assertEquals("Network", values.string("name", "x"));
        assertEquals(5, values.integer("count", 1, 1, 10));
        assertTrue(values.bool("enabled", false));
        assertEquals(Duration.ofMillis(1500), values.duration("wait", Duration.ZERO, Duration.ZERO, Duration.ofMinutes(1)));
        assertEquals(List.of("a", "b"), values.strings("list", List.of()));
        assertEquals(List.of("c"), values.strings("single", List.of()));
        assertEquals("value", values.string("section.key", "x"));
        assertEquals(List.of(), values.problems());
    }

    @Test
    void missingValuesUseTheDefaultWithoutAProblem() {
        final YamlValues values = of("a: 1");
        assertEquals("d", values.string("missing", "d"));
        assertEquals(3, values.integer("missing", 3, 0, 5));
        assertFalse(values.has("missing"));
        assertEquals(List.of(), values.problems());
    }

    @Test
    void invalidValuesAreProblemsAndTheDefaultIsUsed() {
        final YamlValues values = of("""
            count: 50
            enabled: yes please
            wait: soon
            list: {a: 1}
            """);
        assertEquals(1, values.integer("count", 1, 1, 10));
        assertTrue(values.bool("enabled", true));
        assertEquals(Duration.ofSeconds(5), values.duration("wait", Duration.ofSeconds(5), Duration.ZERO, Duration.ofMinutes(1)));
        assertEquals(List.of("x"), values.strings("list", List.of("x")));
        assertEquals(4, values.problems().size());
        assertEquals("count", values.problems().getFirst().path());
        assertEquals("50", values.problems().getFirst().value());
        assertEquals("1", values.problems().getFirst().used());
    }

    @Test
    void durationsAcceptAllUnitsAndPlainSeconds() {
        assertEquals(Duration.ofMillis(250), YamlValues.parseDuration("250ms"));
        assertEquals(Duration.ofSeconds(3), YamlValues.parseDuration("3s"));
        assertEquals(Duration.ofSeconds(3), YamlValues.parseDuration(3));
        assertEquals(Duration.ofSeconds(4), YamlValues.parseDuration("4"));
        assertEquals(Duration.ofMinutes(2), YamlValues.parseDuration("2m"));
        assertEquals(Duration.ofHours(1), YamlValues.parseDuration("1 h"));
        assertEquals(Duration.ofDays(1), YamlValues.parseDuration("1d"));
        assertEquals(null, YamlValues.parseDuration("-1s"));
        assertEquals(null, YamlValues.parseDuration("1.5s"));
        assertEquals(null, YamlValues.parseDuration(-1));
        assertEquals("1500ms", YamlValues.show(Duration.ofMillis(1500)));
        assertEquals("5s", YamlValues.show(Duration.ofSeconds(5)));
        assertEquals("2m", YamlValues.show(Duration.ofMinutes(2)));
    }

    @Test
    void outOfRangeDurationsAreProblems() {
        final YamlValues values = of("wait: 2h");
        assertEquals(Duration.ofSeconds(1), values.duration("wait", Duration.ofSeconds(1), Duration.ZERO, Duration.ofMinutes(5)));
        assertEquals(1, values.problems().size());
    }

    @Test
    void keysWithDotsAreFoundWhole() {
        final YamlValues values = of("""
            forced-hosts:
              lobby.o-net.live:
                - server: lobby
            """);
        final ModuleConfig hosts = values.section("forced-hosts");
        assertEquals(Set.of("lobby.o-net.live"), hosts.keys(""));
        final List<ModuleConfig> targets = hosts.sections("lobby.o-net.live");
        assertEquals(1, targets.size());
        assertEquals("lobby", targets.getFirst().string("server", ""));
    }

    @Test
    void sectionsShareTheFilesProblemsAndNameTheirPath() {
        final YamlValues values = of("""
            targets:
              - server: m4u
                when-unavailable: maybe
              - just text
            """);
        final List<ModuleConfig> targets = values.sections("targets");
        assertEquals(1, targets.size());
        targets.getFirst().bool("when-unavailable", false);
        assertEquals(List.of("targets[1]", "targets[0].when-unavailable"), values.problems().stream().map(p -> p.path()).toList());
    }

    @Test
    void problemsReachTheListenerAlsoWhenFoundEarlier() {
        final YamlValues values = of("count: x");
        values.integer("count", 1, 0, 5);
        final List<String> seen = new java.util.ArrayList<>();
        values.onProblem(problem -> seen.add(problem.path()));
        values.bool("count", false);
        assertEquals(List.of("count", "count"), seen);
    }
}
