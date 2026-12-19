package de.drhadrian.oNetwork;

import de.drhadrian.oNetwork.api.module.Module;
import de.drhadrian.oNetwork.config.ConfigFile;
import de.drhadrian.oNetwork.config.MainConfig;
import de.drhadrian.oNetwork.config.YamlFiles;
import de.drhadrian.oNetwork.config.YamlValues;
import de.drhadrian.oNetwork.module.fallback.FallbackSettings;
import de.drhadrian.oNetwork.module.join.JoinSettings;
import de.drhadrian.oNetwork.testing.TestCore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Every bundled config (main and per module) loads without a single warning, and loading it twice changes nothing. */
class ConfigDefaultsTest {

    @TempDir
    Path folder;

    @Test
    void theMainConfigLoadsWithoutWarnings() {
        final ConfigFile file = ConfigFile.load(this.folder, MainConfig.FILE, ConfigFile.bundled(MainConfig.class, "config.yml"),
            Set.of(), LoggerFactory.getLogger("test"));
        final Set<String> ids = new LinkedHashSet<>();
        Modules.all().forEach(module -> ids.add(module.info().id()));
        MainConfig.read(file.values(), ids, Set.of(), Set.of("m4u", "lobby"));
        assertEquals(List.of(), file.values().problems());
    }

    @Test
    void everyModuleConfigLoadsWithoutWarnings() {
        for (final Module module : Modules.all()) {
            final String relative = "modules/" + module.info().id() + "/config.yml";
            final ConfigFile file = ConfigFile.load(this.folder, relative, TestCore.bundledConfig(module),
                module.freeFormConfigSections(), LoggerFactory.getLogger("test"));
            switch (module.info().id()) {
                case "join" -> JoinSettings.read(file.values());
                case "fallback" -> FallbackSettings.read(file.values());
                default -> throw new AssertionError("no settings test for module " + module.info().id());
            }
            assertEquals(List.of(), file.values().problems(), relative);
        }
    }

    @Test
    void loadingTheWrittenFilesAgainAddsNothing() throws Exception {
        final YamlFiles.Loaded first = YamlFiles.load(this.folder.resolve("config.yml"), ConfigFile.bundled(MainConfig.class, "config.yml"), Set.of());
        assertEquals(true, first.created());
        assertEquals(List.of(), YamlFiles.load(this.folder.resolve("config.yml"), ConfigFile.bundled(MainConfig.class, "config.yml"), Set.of()).added());
        for (final Module module : Modules.all()) {
            final Path file = this.folder.resolve("modules/" + module.info().id() + "/config.yml");
            YamlFiles.load(file, TestCore.bundledConfig(module), module.freeFormConfigSections());
            assertEquals(List.of(), YamlFiles.load(file, TestCore.bundledConfig(module), module.freeFormConfigSections()).added());
        }
    }

    @Test
    void theBundledModuleConfigsParse() {
        for (final Module module : Modules.all()) {
            assertEquals(2, new YamlValues("x", YamlFiles.values(TestCore.bundledConfig(module))).integer("config-version", 0, 0, 10));
        }
    }
}
