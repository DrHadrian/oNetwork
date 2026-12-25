package de.drhadrian.oNetwork.api.config;

import java.time.Duration;
import java.util.List;
import java.util.Set;

/**
 * Typed, validated reading of a YAML config file (or a section or list entry of it).
 *
 * <p>Every getter returns a usable value: a missing, wrong-typed or out-of-range value is recorded
 * as a {@link ConfigProblem} (shown in the console, {@code /network reload} and {@code /network status})
 * and the default is returned instead. Paths use dots ({@code ping.timeout}).
 */
public interface ModuleConfig {

    /** The file name shown in problems, e.g. {@code modules/join/config.yml}. */
    String file();

    /** Whether {@code path} has a value. */
    boolean has(String path);

    String string(String path, String def);

    boolean bool(String path, boolean def);

    int integer(String path, int def, int min, int max);

    /**
     * A duration written as a number with a unit: {@code 500ms}, {@code 5s}, {@code 2m}, {@code 1h};
     * a plain number means seconds.
     */
    Duration duration(String path, Duration def, Duration min, Duration max);

    /** A list of texts; a single text counts as a list of one. */
    List<String> strings(String path, List<String> def);

    /** The keys directly below {@code path}, in file order (empty when it isn't a section). */
    Set<String> keys(String path);

    /** The section at {@code path} as its own config (empty when missing). */
    ModuleConfig section(String path);

    /** The entries of a list of sections ({@code - server: m4u}); entries that aren't sections are problems and skipped. */
    List<ModuleConfig> sections(String path);

    /** Records a problem found by the module's own validation (e.g. a server name that isn't registered). */
    void problem(String path, Object value, String reason, Object used);

    /** Problems found so far in this file. */
    List<ConfigProblem> problems();
}
