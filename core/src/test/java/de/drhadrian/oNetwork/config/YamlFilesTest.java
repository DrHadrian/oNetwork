package de.drhadrian.oNetwork.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class YamlFilesTest {

    private static final String BUNDLED = """
        # Top comment
        config-version: 2

        # The name
        name: Network
        # Ping settings
        pings:
          # how often
          interval: 5s
          timeout: 2s
        servers:
          m4u: M4U
          lobby: Lobby
        """;

    @TempDir
    Path folder;

    @Test
    void aMissingFileIsCreatedFromTheBundledOne() throws Exception {
        final Path file = this.folder.resolve("sub/config.yml");
        final YamlFiles.Loaded loaded = YamlFiles.load(file, BUNDLED, Set.of());
        assertTrue(loaded.created());
        assertEquals(BUNDLED, Files.readString(file, StandardCharsets.UTF_8));
        assertEquals("Network", loaded.values().get("name"));
    }

    @Test
    void missingKeysAreAddedAndTheAdminsValuesAndCommentsStay() throws Exception {
        final Path file = this.folder.resolve("config.yml");
        Files.writeString(file, """
            # My own comment
            config-version: 2
            name: MyNet # inline note
            pings:
              interval: 10s
            """);
        final YamlFiles.Loaded loaded = YamlFiles.load(file, BUNDLED, Set.of());
        assertEquals(List.of("pings.timeout", "servers"), loaded.added());
        final String text = Files.readString(file, StandardCharsets.UTF_8);
        assertTrue(text.contains("# My own comment"), text);
        assertTrue(text.contains("inline note"), text);
        assertTrue(text.contains("name: MyNet"), text);
        assertTrue(text.contains("interval: 10s"), text);
        assertTrue(text.contains("timeout: 2s"), text);
        assertTrue(text.contains("m4u: M4U"), text);
        assertEquals("MyNet", loaded.values().get("name"));
        assertEquals("2s", ((Map<?, ?>) loaded.values().get("pings")).get("timeout"));
        // Loading again finds nothing to add.
        assertEquals(List.of(), YamlFiles.load(file, BUNDLED, Set.of()).added());
    }

    @Test
    void freeFormSectionsAreNeverCompleted() throws Exception {
        final Path file = this.folder.resolve("config.yml");
        Files.writeString(file, """
            config-version: 2
            name: Network
            pings:
              interval: 5s
              timeout: 2s
            servers:
              events: Events
            """);
        final YamlFiles.Loaded loaded = YamlFiles.load(file, BUNDLED, Set.of("servers"));
        assertEquals(List.of(), loaded.added());
        assertEquals(Map.of("events", "Events"), loaded.values().get("servers"));
    }

    @Test
    void anUnreadableFileIsLeftAloneAndTheDefaultsAreUsed() throws Exception {
        final Path file = this.folder.resolve("config.yml");
        final String broken = "name: [unclosed\n  pings: : :\n";
        Files.writeString(file, broken);
        final YamlFiles.Loaded loaded = YamlFiles.load(file, BUNDLED, Set.of());
        assertNotNull(loaded.unreadable());
        assertEquals("Network", loaded.values().get("name"));
        assertEquals(broken, Files.readString(file, StandardCharsets.UTF_8));
    }

    @Test
    void duplicateKeysMakeAFileUnreadable() throws Exception {
        final Path file = this.folder.resolve("config.yml");
        Files.writeString(file, "name: a\nname: b\n");
        assertNotNull(YamlFiles.load(file, BUNDLED, Set.of()).unreadable());
    }

    @Test
    void anEmptyFileIsWrittenAgain() throws Exception {
        final Path file = this.folder.resolve("config.yml");
        Files.writeString(file, "\n");
        final YamlFiles.Loaded loaded = YamlFiles.load(file, BUNDLED, Set.of());
        assertTrue(loaded.created());
        assertNull(loaded.unreadable());
        assertEquals(BUNDLED, Files.readString(file, StandardCharsets.UTF_8));
    }

    @Test
    void setChangesOneValueAndKeepsTheRest() throws Exception {
        final Path file = this.folder.resolve("config.yml");
        Files.writeString(file, BUNDLED.replace("servers:", "modules:\n  join:\n    # on or off\n    enabled: true\nservers:"));
        YamlFiles.set(file, List.of("modules", "join", "enabled"), false);
        YamlFiles.set(file, List.of("modules", "fallback", "enabled"), true);
        final String text = Files.readString(file, StandardCharsets.UTF_8);
        assertTrue(text.contains("# on or off"), text);
        assertTrue(text.contains("# Ping settings"), text);
        final Map<String, Object> values = YamlFiles.values(text);
        final Map<?, ?> modules = (Map<?, ?>) values.get("modules");
        assertEquals(false, ((Map<?, ?>) modules.get("join")).get("enabled"));
        assertEquals(true, ((Map<?, ?>) modules.get("fallback")).get("enabled"));
        assertEquals("Network", values.get("name"));
    }

    @Test
    void writingIsAtomicAndLeavesNoTempFiles() throws Exception {
        final Path file = this.folder.resolve("config.yml");
        YamlFiles.writeAtomically(file, "a: 1\n");
        YamlFiles.writeAtomically(file, "a: 2\n");
        try (var files = Files.list(this.folder)) {
            assertEquals(List.of(file), files.toList());
        }
        assertFalse(Files.readString(file).contains("1"));
    }
}
