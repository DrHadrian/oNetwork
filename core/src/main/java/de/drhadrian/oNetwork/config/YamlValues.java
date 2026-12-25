package de.drhadrian.oNetwork.config;

import de.drhadrian.oNetwork.api.config.ConfigProblem;
import de.drhadrian.oNetwork.api.config.ModuleConfig;
import org.jspecify.annotations.Nullable;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.function.Consumer;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * {@link ModuleConfig} over values parsed from YAML. Sections and list entries share their file's
 * problem list. Read-only after loading; safe to read from any thread.
 */
public final class YamlValues implements ModuleConfig {

    private static final Pattern DURATION = Pattern.compile("(\\d{1,9})\\s*(ms|s|m|h|d)?");

    /** The problems of one file, shared by its sections; reported to a listener (the console) as they are found. */
    private static final class ProblemLog {
        private final List<ConfigProblem> problems = new ArrayList<>();
        private @Nullable Consumer<ConfigProblem> listener;

        synchronized void add(final ConfigProblem problem) {
            this.problems.add(problem);
            if (this.listener != null) {
                this.listener.accept(problem);
            }
        }

        synchronized void listen(final Consumer<ConfigProblem> listener) {
            this.listener = listener;
            this.problems.forEach(listener);
        }

        synchronized List<ConfigProblem> all() {
            return List.copyOf(this.problems);
        }
    }

    private final String file;
    private final String prefix;
    private final Map<String, Object> root;
    private final ProblemLog problems;

    /** A whole file. */
    public YamlValues(final String file, final Map<String, Object> root) {
        this(file, "", root, new ProblemLog());
    }

    private YamlValues(final String file, final String prefix, final Map<String, Object> root, final ProblemLog problems) {
        this.file = file;
        this.prefix = prefix;
        this.root = root;
        this.problems = problems;
    }

    @Override
    public String file() {
        return this.file;
    }

    private String label(final String path) {
        return this.prefix.isEmpty() ? path : this.prefix + "." + path;
    }

    private @Nullable Object raw(final String path) {
        return raw(this.root, path);
    }

    /**
     * The value at {@code path}: a key that contains dots itself (a hostname like {@code lobby.o-net.live})
     * is found as a whole before the path is split into sections.
     */
    private static @Nullable Object raw(final Map<?, ?> map, final String path) {
        if (map.containsKey(path)) {
            return map.get(path);
        }
        final int dot = path.indexOf('.');
        if (dot < 0) {
            return null;
        }
        return map.get(path.substring(0, dot)) instanceof final Map<?, ?> section ? raw(section, path.substring(dot + 1)) : null;
    }

    @Override
    public boolean has(final String path) {
        return this.raw(path) != null;
    }

    @Override
    public String string(final String path, final String def) {
        final Object value = this.raw(path);
        if (value == null) {
            return def;
        }
        if (value instanceof String || value instanceof Number || value instanceof Boolean) {
            return String.valueOf(value);
        }
        this.problem(path, value, "is not text", def);
        return def;
    }

    @Override
    public boolean bool(final String path, final boolean def) {
        final Object value = this.raw(path);
        if (value == null) {
            return def;
        }
        if (value instanceof final Boolean bool) {
            return bool;
        }
        this.problem(path, value, "must be true or false", def);
        return def;
    }

    @Override
    public int integer(final String path, final int def, final int min, final int max) {
        final Object value = this.raw(path);
        if (value == null) {
            return def;
        }
        if (value instanceof Integer || value instanceof Long) {
            final long number = ((Number) value).longValue();
            if (number >= min && number <= max) {
                return (int) number;
            }
        }
        this.problem(path, value, "must be a whole number from " + min + " to " + max, def);
        return def;
    }

    @Override
    public Duration duration(final String path, final Duration def, final Duration min, final Duration max) {
        final Object value = this.raw(path);
        if (value == null) {
            return def;
        }
        final Duration parsed = parseDuration(value);
        if (parsed != null && parsed.compareTo(min) >= 0 && parsed.compareTo(max) <= 0) {
            return parsed;
        }
        this.problem(path, value, "must be a duration from " + show(min) + " to " + show(max) + " (like 500ms, 5s, 2m)", show(def));
        return def;
    }

    /** Parses {@code 500ms}, {@code 5s}, {@code 2m}, {@code 1h}, {@code 1d} or a plain number of seconds; null if invalid. */
    public static @Nullable Duration parseDuration(final Object value) {
        if (value instanceof Integer || value instanceof Long) {
            final long seconds = ((Number) value).longValue();
            return seconds < 0 ? null : Duration.ofSeconds(seconds);
        }
        if (!(value instanceof final String text)) {
            return null;
        }
        final Matcher matcher = DURATION.matcher(text.trim().toLowerCase(java.util.Locale.ROOT));
        if (!matcher.matches()) {
            return null;
        }
        final long amount = Long.parseLong(matcher.group(1));
        final String unit = matcher.group(2) == null ? "s" : matcher.group(2);
        return switch (unit) {
            case "ms" -> Duration.ofMillis(amount);
            case "m" -> Duration.ofMinutes(amount);
            case "h" -> Duration.ofHours(amount);
            case "d" -> Duration.ofDays(amount);
            default -> Duration.ofSeconds(amount);
        };
    }

    /** A duration the way the config writes it ({@code 1500ms}, {@code 5s}, {@code 2m}). */
    public static String show(final Duration duration) {
        final long millis = duration.toMillis();
        if (millis % 60_000 == 0 && millis >= 60_000) {
            return millis / 60_000 + "m";
        }
        if (millis % 1000 == 0) {
            return millis / 1000 + "s";
        }
        return millis + "ms";
    }

    @Override
    public List<String> strings(final String path, final List<String> def) {
        final Object value = this.raw(path);
        if (value == null) {
            return def;
        }
        if (value instanceof String || value instanceof Number || value instanceof Boolean) {
            return List.of(String.valueOf(value));
        }
        if (value instanceof final List<?> list) {
            final List<String> result = new ArrayList<>(list.size());
            for (final Object entry : list) {
                if (entry instanceof String || entry instanceof Number || entry instanceof Boolean) {
                    result.add(String.valueOf(entry));
                } else {
                    this.problem(path, value, "must be a list of texts", def);
                    return def;
                }
            }
            return List.copyOf(result);
        }
        this.problem(path, value, "must be a list of texts", def);
        return def;
    }

    @Override
    public Set<String> keys(final String path) {
        final Object value = path.isEmpty() ? this.root : this.raw(path);
        if (!(value instanceof final Map<?, ?> map)) {
            return Set.of();
        }
        final Set<String> keys = new LinkedHashSet<>();
        map.keySet().forEach(key -> keys.add(String.valueOf(key)));
        return Collections.unmodifiableSet(keys);
    }

    @Override
    public ModuleConfig section(final String path) {
        final Object value = this.raw(path);
        if (value instanceof final Map<?, ?> map) {
            return new YamlValues(this.file, this.label(path), stringKeys(map), this.problems);
        }
        if (value != null) {
            this.problem(path, value, "must be a section (key: value lines)", "nothing");
        }
        return new YamlValues(this.file, this.label(path), Map.of(), this.problems);
    }

    @Override
    public List<ModuleConfig> sections(final String path) {
        final Object value = this.raw(path);
        if (value == null) {
            return List.of();
        }
        if (!(value instanceof final List<?> list)) {
            this.problem(path, value, "must be a list", "an empty list");
            return List.of();
        }
        final List<ModuleConfig> result = new ArrayList<>(list.size());
        for (int i = 0; i < list.size(); i++) {
            final Object entry = list.get(i);
            final String entryLabel = this.label(path) + "[" + i + "]";
            if (entry instanceof final Map<?, ?> map) {
                result.add(new YamlValues(this.file, entryLabel, stringKeys(map), this.problems));
            } else {
                this.problems.add(new ConfigProblem(this.file, entryLabel, String.valueOf(entry), "must be a section (key: value lines)", "nothing (skipped)"));
            }
        }
        return List.copyOf(result);
    }

    private static Map<String, Object> stringKeys(final Map<?, ?> map) {
        final Map<String, Object> result = new java.util.LinkedHashMap<>();
        map.forEach((key, value) -> result.put(String.valueOf(key), value));
        return result;
    }

    @Override
    public void problem(final String path, final @Nullable Object value, final String reason, final Object used) {
        this.problems.add(new ConfigProblem(this.file, this.label(path), value == null ? "<missing>" : String.valueOf(value), reason, String.valueOf(used)));
    }

    @Override
    public List<ConfigProblem> problems() {
        return this.problems.all();
    }

    /** Reports every problem found so far, and every later one, to {@code listener} (e.g. the console). */
    public void onProblem(final Consumer<ConfigProblem> listener) {
        this.problems.listen(listener);
    }
}
