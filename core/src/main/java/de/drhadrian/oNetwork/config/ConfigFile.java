package de.drhadrian.oNetwork.config;

import de.drhadrian.oNetwork.api.config.ConfigProblem;
import org.slf4j.Logger;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * One config file of the plugin folder: created from its bundled copy, completed with new keys, read
 * into {@link YamlValues}. Problems (unreadable file, newer layout, invalid values) end up in
 * {@link YamlValues#problems()}; nothing here throws for a bad file.
 */
public final class ConfigFile {

    private final YamlValues values;

    private ConfigFile(final YamlValues values) {
        this.values = values;
    }

    public YamlValues values() {
        return this.values;
    }

    /**
     * @param folder    the plugin folder
     * @param relative  the file's path in it, e.g. {@code modules/join/config.yml}
     * @param bundled   the bundled default file's text
     * @param freeForm  dotted paths of sections whose entries the admin names (never completed)
     */
    public static ConfigFile load(final Path folder, final String relative, final String bundled, final Set<String> freeForm, final Logger logger) {
        final Path file = folder.resolve(relative);
        YamlFiles.Loaded loaded;
        try {
            loaded = YamlFiles.load(file, bundled, freeForm);
        } catch (final IOException e) {
            loaded = new YamlFiles.Loaded(YamlFiles.values(bundled), List.of(), false, "it can't be read or created (" + e.getMessage() + ")", null);
        }
        final YamlValues values = new YamlValues(relative, loaded.values());
        if (loaded.created()) {
            logger.info("Created {} with the default settings.", relative);
        }
        if (!loaded.added().isEmpty()) {
            logger.info("{}: added {} new {} with their defaults: {}", relative, loaded.added().size(),
                loaded.added().size() == 1 ? "setting" : "settings", String.join(", ", loaded.added()));
        }
        if (loaded.unreadable() != null) {
            values.problem("(file)", "", "can't be read: " + loaded.unreadable(), "the default settings until it is fixed");
        }
        if (loaded.notSaved() != null) {
            values.problem("(file)", "", "new settings couldn't be saved into it: " + loaded.notSaved(), "their defaults");
        }
        final int bundledVersion = versionOf(YamlFiles.values(bundled));
        final int version = values.integer("config-version", bundledVersion, 1, Integer.MAX_VALUE);
        if (version < bundledVersion) {
            values.problem("config-version", version, "is from an older oNetwork; there is no upgrade path (see the README): "
                + "move the old file away and restart to get the new defaults, then copy your settings over", "the values that still fit");
        } else if (version > bundledVersion) {
            values.problem("config-version", version, "is newer than this oNetwork version knows (" + bundledVersion
                + "); the file may be from a newer release", "the values that still fit");
        }
        return new ConfigFile(values);
    }

    private static int versionOf(final Map<String, Object> values) {
        return values.get("config-version") instanceof final Integer version ? version : 1;
    }

    /** Logs every problem of the file as a warning (key, bad value, the value used instead). */
    public static void logProblems(final List<ConfigProblem> problems, final Logger logger) {
        for (final ConfigProblem problem : problems) {
            logger.warn(problem.describe());
        }
    }

    /** Reads a bundled resource (UTF-8) from the class loader of {@code owner}. */
    public static String bundled(final Class<?> owner, final String resource) {
        try (InputStream in = owner.getClassLoader().getResourceAsStream(resource)) {
            if (in == null) {
                throw new IllegalStateException("bundled resource " + resource + " is missing from the jar");
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (final IOException e) {
            throw new UncheckedIOException("bundled resource " + resource + " can't be read", e);
        }
    }
}
