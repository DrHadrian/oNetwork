package de.drhadrian.oNetwork.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** C8: no migration from 1.0; an old file is reported, never rewritten. */
class ConfigVersionTest {

    @TempDir
    Path folder;

    @Test
    void aFileFromOneZeroIsReportedAndKeptAsItIs() throws Exception {
        Files.writeString(this.folder.resolve("config.yml"), "config-version: 1\nprefix-name: Old\n");
        final ConfigFile file = ConfigFile.load(this.folder, "config.yml", ConfigFile.bundled(MainConfig.class, "config.yml"),
            Set.of("groups", "pelican.servers"), LoggerFactory.getLogger("test"));
        final List<String> paths = file.values().problems().stream().map(problem -> problem.path()).toList();
        assertEquals(List.of("config-version"), paths);
        assertTrue(file.values().problems().getFirst().describe().contains("no upgrade path"));
        assertEquals("Old", file.values().string("prefix-name", "Network"));
        assertTrue(Files.readString(this.folder.resolve("config.yml")).contains("config-version: 1"));
    }
}
