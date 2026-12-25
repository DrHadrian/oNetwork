package de.drhadrian.oNetwork;

import com.mojang.brigadier.tree.CommandNode;
import com.mojang.brigadier.tree.LiteralCommandNode;
import com.velocitypowered.api.command.CommandSource;
import de.drhadrian.oNetwork.api.health.HealthCheck;
import de.drhadrian.oNetwork.api.module.Module;
import de.drhadrian.oNetwork.api.service.FallbackService;
import de.drhadrian.oNetwork.config.YamlFiles;
import de.drhadrian.oNetwork.text.Lang;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Every language file has the same keys as en.yml, every value parses, every key the code uses exists. */
class LangFilesTest {

    private static final List<String> SOURCES = List.of("api/src/main/java", "core/src/main/java",
        "module-join/src/main/java", "module-fallback/src/main/java", "plugin/src/main/java");
    private static final Pattern KEY = Pattern.compile("\"(onetwork\\.[a-z0-9.-]+)");

    @TempDir
    Path folder;

    private static Map<String, Object> keys(final String language) {
        return Lang.flatten(YamlFiles.values(Lang.bundled(language)));
    }

    @Test
    void everyLanguageHasTheSameKeysAsEnglish() {
        final Set<String> english = new TreeSet<>(keys("en").keySet());
        for (final String language : Lang.BUNDLED) {
            assertEquals(english, new TreeSet<>(keys(language).keySet()), language + ".yml has missing or extra keys");
        }
    }

    @Test
    void everyValueIsValidMiniMessageWithOurTags() {
        final MiniMessage mm = Lang.miniMessage("Network");
        final Map<String, Object> english = keys("en");
        for (final String language : Lang.BUNDLED) {
            for (final Map.Entry<String, Object> entry : keys(language).entrySet()) {
                assertTrue(entry.getValue() instanceof String, language + ": " + entry.getKey() + " is not text");
                assertNull(Lang.invalidReason(mm, (String) entry.getValue(), (String) english.get(entry.getKey())),
                    language + ": " + entry.getKey());
            }
        }
    }

    @Test
    void everyKeyTheCodeUsesExists() throws Exception {
        final Set<String> known = keys("en").keySet();
        final Set<String> permissions = permissionStrings();
        final List<String> missing = new ArrayList<>();
        for (final String key : keysInCode()) {
            if (permissions.contains(key) || permissions.contains(key + "*")) {
                continue; // a permission (or the prefix of a wildcard), not a lang key
            }
            final boolean dynamic = key.endsWith(".") || key.endsWith("-");
            final boolean found = dynamic ? known.stream().anyMatch(k -> k.startsWith(key)) : known.contains(key);
            if (!found) {
                missing.add(key);
            }
        }
        assertEquals(List.of(), missing);
    }

    @Test
    void everyKeyBuiltAtRuntimeExists() throws Exception {
        final Set<String> known = keys("en").keySet();
        final List<String> expected = new ArrayList<>();
        for (final String state : List.of("enabled", "disabled", "failed", "waiting")) {
            expected.add("onetwork.module.state." + state);
        }
        for (final String check : List.of("version", "config", "languages", "modules", "environment", "module-config",
            "groups", "server-states", "bridge", "pelican")) {
            expected.add("onetwork.status.check." + check);
        }
        for (final String suffix : List.of("ok", "warn", "fail")) {
            expected.add("onetwork.status.line-" + suffix);
            expected.add("onetwork.status.sub-line-" + suffix);
        }
        for (final String state : List.of("up", "up-no-limit", "full", "down", "unknown")) {
            expected.add("onetwork.server.state." + state);
        }
        for (final de.drhadrian.oNetwork.api.network.ServerState state : de.drhadrian.oNetwork.api.network.ServerState.values()) {
            if (state != de.drhadrian.oNetwork.api.network.ServerState.ONLINE) {
                expected.add("onetwork.server.state." + de.drhadrian.oNetwork.api.text.ServerStates.key(state));
            }
        }
        for (final String key : List.of("restarting", "crashed")) {
            expected.add("onetwork.server.state." + key + "-eta");
            expected.add("onetwork.motd." + key + "-eta");
        }
        for (final String key : List.of("restarting", "starting", "stopping", "maintenance", "crashed", "offline")) {
            expected.add("onetwork.motd." + key);
        }
        for (final String key : List.of("restarting", "starting", "away")) {
            expected.add("onetwork.fallback.action-bar." + key);
            expected.add("onetwork.fallback.action-bar." + key + "-eta");
        }
        for (final String kind : List.of("restart", "crash", "unavailable")) {
            expected.add("onetwork.fallback.moved-" + kind);
            expected.add("onetwork.fallback.title-" + kind);
        }
        for (final FallbackService.Cause cause : FallbackService.Cause.values()) {
            expected.add("onetwork.fallback.cause." + cause.name().toLowerCase(Locale.ROOT));
        }
        for (final String unit : List.of("day", "hour", "minute", "second")) {
            expected.add("onetwork.format." + unit);
        }
        for (final Module module : Modules.all()) {
            final String id = module.info().id();
            expected.add("onetwork." + id + ".about");
            for (final HealthCheck check : module.healthChecks()) {
                expected.add("onetwork." + id + ".check." + check.id());
            }
        }
        for (final LiteralCommandNode<CommandSource> subtree : Modules.enabledSubtrees(this.folder)) {
            for (final CommandNode<CommandSource> child : subtree.getChildren()) {
                expected.add("onetwork." + subtree.getLiteral() + ".description." + child.getName());
            }
        }
        final List<String> missing = expected.stream().filter(key -> !known.contains(key)).toList();
        assertEquals(List.of(), missing);
    }

    /** Every string literal in the main sources that looks like a lang key. */
    static Set<String> keysInCode() throws IOException {
        final Set<String> found = new TreeSet<>();
        for (final String root : SOURCES) {
            try (Stream<Path> files = Files.walk(Path.of(root))) {
                for (final Path file : files.filter(f -> f.toString().endsWith(".java")).toList()) {
                    final Matcher matcher = KEY.matcher(Files.readString(file, StandardCharsets.UTF_8));
                    while (matcher.find()) {
                        found.add(matcher.group(1));
                    }
                }
            }
        }
        assertTrue(found.size() > 50, "the test reads the real sources (run from the project folder)");
        return found;
    }

    /** Every permission constant (they look like keys but aren't). */
    static Set<String> permissionStrings() throws IllegalAccessException {
        final Set<String> result = new HashSet<>();
        for (final Class<?> type : PermissionsTest.PERMISSION_CLASSES) {
            for (final Field field : type.getFields()) {
                if (Modifier.isStatic(field.getModifiers()) && field.getType() == String.class) {
                    result.add((String) field.get(null));
                }
            }
        }
        return result;
    }
}
