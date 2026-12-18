package de.drhadrian.oNetwork.config;

import org.jspecify.annotations.Nullable;
import org.yaml.snakeyaml.DumperOptions;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.nodes.MappingNode;
import org.yaml.snakeyaml.nodes.Node;
import org.yaml.snakeyaml.nodes.NodeTuple;
import org.yaml.snakeyaml.nodes.ScalarNode;
import org.yaml.snakeyaml.nodes.Tag;
import org.yaml.snakeyaml.representer.Representer;

import java.io.IOException;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Reads and updates YAML files (configs and lang files) without losing the admin's values or comments.
 *
 * <p>On load, keys of the bundled default that the admin's file lacks are added with their default
 * value and comment, in the bundled order, and the file is saved atomically. Sections listed as
 * free-form (whose entries the admin names, like {@code chains} or {@code display-names}) are only
 * added when missing as a whole; their entries are never completed. A file that can't be parsed is
 * left untouched and the bundled defaults are used.
 */
public final class YamlFiles {

    private YamlFiles() {
    }

    /**
     * The result of {@link #load}.
     *
     * @param values     the values in effect (the admin's file, or the bundled defaults if it can't be read)
     * @param added      keys added from the bundled default (dotted paths)
     * @param created    the file didn't exist and was written from the bundled default
     * @param unreadable why the admin's file couldn't be read (then {@code values} are the defaults), or null
     * @param notSaved   why an update couldn't be saved, or null
     */
    public record Loaded(Map<String, Object> values, List<String> added, boolean created,
                         @Nullable String unreadable, @Nullable String notSaved) {
    }

    /** Loads {@code file}, creating it from {@code bundled} or completing it with keys {@code bundled} has. */
    public static Loaded load(final Path file, final String bundled, final Set<String> freeForm) throws IOException {
        final Map<String, Object> defaults = values(bundled);
        if (!Files.exists(file)) {
            Files.createDirectories(file.toAbsolutePath().getParent());
            writeAtomically(file, bundled);
            return new Loaded(defaults, List.of(), true, null, null);
        }
        final String text = Files.readString(file, StandardCharsets.UTF_8);
        final Node adminRoot;
        final Map<String, Object> adminValues;
        try {
            adminRoot = yaml().compose(new StringReader(text));
            adminValues = text.isBlank() ? Map.of() : values(text);
        } catch (final RuntimeException e) {
            return new Loaded(defaults, List.of(), false, firstLine(e.getMessage()), null);
        }
        if (adminRoot == null || text.isBlank()) {
            // An empty file: start again from the bundled one.
            writeAtomically(file, bundled);
            return new Loaded(defaults, List.of(), true, null, null);
        }
        if (!(adminRoot instanceof final MappingNode adminMap)) {
            return new Loaded(defaults, List.of(), false, "the file is not a list of settings (key: value)", null);
        }
        final MappingNode defaultMap = (MappingNode) yaml().compose(new StringReader(bundled));
        final List<String> added = new ArrayList<>();
        merge(adminMap, defaultMap, "", freeForm, added);
        if (added.isEmpty()) {
            return new Loaded(adminValues, List.of(), false, null, null);
        }
        final String merged = serialize(adminMap);
        try {
            writeAtomically(file, merged);
        } catch (final IOException e) {
            return new Loaded(values(merged), List.copyOf(added), false, null, e.getMessage());
        }
        return new Loaded(values(merged), List.copyOf(added), false, null, null);
    }

    /** Parses YAML text into plain maps, lists and scalars (no custom types). */
    public static Map<String, Object> values(final String text) {
        final LoaderOptions options = new LoaderOptions();
        options.setAllowDuplicateKeys(false);
        final Object loaded = new Yaml(new SafeConstructor(options)).load(text);
        if (loaded == null) {
            return Map.of();
        }
        if (!(loaded instanceof Map<?, ?> map)) {
            throw new IllegalArgumentException("the file is not a list of settings (key: value)");
        }
        final Map<String, Object> result = new LinkedHashMap<>();
        map.forEach((key, value) -> result.put(String.valueOf(key), value));
        return result;
    }

    /**
     * Sets one scalar in {@code file}, keeping everything else (values, comments, order). Missing
     * sections on the way are created.
     *
     * @param path  the key's sections and name, e.g. {@code ["modules", "join", "enabled"]}
     * @param value the new value: a Boolean, Number or String
     */
    public static void set(final Path file, final List<String> path, final Object value) throws IOException {
        final String text = Files.exists(file) ? Files.readString(file, StandardCharsets.UTF_8) : "";
        final Node root = text.isBlank() ? null : yaml().compose(new StringReader(text));
        final MappingNode map = root instanceof final MappingNode m ? m : new MappingNode(Tag.MAP, new ArrayList<>(), DumperOptions.FlowStyle.BLOCK);
        MappingNode current = map;
        for (int i = 0; i < path.size() - 1; i++) {
            final String key = path.get(i);
            final NodeTuple found = find(current, key);
            if (found != null && found.getValueNode() instanceof final MappingNode section) {
                current = section;
            } else {
                final MappingNode section = new MappingNode(Tag.MAP, new ArrayList<>(), DumperOptions.FlowStyle.BLOCK);
                replace(current, key, section);
                current = section;
            }
        }
        final Tag tag = value instanceof Boolean ? Tag.BOOL : value instanceof Integer || value instanceof Long ? Tag.INT : Tag.STR;
        replace(current, path.getLast(), new ScalarNode(tag, String.valueOf(value), null, null, DumperOptions.ScalarStyle.PLAIN));
        writeAtomically(file, serialize(map));
    }

    private static void merge(final MappingNode admin, final MappingNode defaults, final String prefix,
                              final Set<String> freeForm, final List<String> added) {
        int insertAt = 0;
        for (final NodeTuple tuple : defaults.getValue()) {
            final String key = keyOf(tuple);
            if (key == null) {
                continue;
            }
            final String path = prefix.isEmpty() ? key : prefix + "." + key;
            final int index = indexOf(admin, key);
            if (index < 0) {
                admin.getValue().add(Math.min(insertAt, admin.getValue().size()), tuple);
                insertAt++;
                added.add(path);
                continue;
            }
            insertAt = index + 1;
            final Node adminValue = admin.getValue().get(index).getValueNode();
            if (!freeForm.contains(path) && adminValue instanceof final MappingNode adminSection
                && tuple.getValueNode() instanceof final MappingNode defaultSection) {
                merge(adminSection, defaultSection, path, freeForm, added);
            }
        }
    }

    private static @Nullable String keyOf(final NodeTuple tuple) {
        return tuple.getKeyNode() instanceof final ScalarNode scalar ? scalar.getValue() : null;
    }

    private static int indexOf(final MappingNode map, final String key) {
        final List<NodeTuple> tuples = map.getValue();
        for (int i = 0; i < tuples.size(); i++) {
            if (key.equals(keyOf(tuples.get(i)))) {
                return i;
            }
        }
        return -1;
    }

    private static @Nullable NodeTuple find(final MappingNode map, final String key) {
        final int index = indexOf(map, key);
        return index < 0 ? null : map.getValue().get(index);
    }

    private static void replace(final MappingNode map, final String key, final Node value) {
        final int index = indexOf(map, key);
        if (index < 0) {
            map.getValue().add(new NodeTuple(new ScalarNode(Tag.STR, key, null, null, DumperOptions.ScalarStyle.PLAIN), value));
        } else {
            final NodeTuple old = map.getValue().get(index);
            if (old.getValueNode() instanceof final ScalarNode oldScalar && value instanceof final ScalarNode newScalar) {
                newScalar.setInLineComments(oldScalar.getInLineComments());
            }
            map.getValue().set(index, new NodeTuple(old.getKeyNode(), value));
        }
    }

    private static Yaml yaml() {
        final LoaderOptions loader = new LoaderOptions();
        loader.setProcessComments(true);
        loader.setAllowDuplicateKeys(false);
        final DumperOptions dumper = dumperOptions();
        return new Yaml(new SafeConstructor(loader), new Representer(dumper), dumper, loader);
    }

    private static DumperOptions dumperOptions() {
        final DumperOptions dumper = new DumperOptions();
        dumper.setProcessComments(true);
        dumper.setDefaultFlowStyle(DumperOptions.FlowStyle.BLOCK);
        dumper.setIndent(2);
        dumper.setIndicatorIndent(2);
        dumper.setIndentWithIndicator(true);
        dumper.setWidth(4096);
        dumper.setSplitLines(false);
        return dumper;
    }

    private static String serialize(final Node root) {
        final StringWriter out = new StringWriter();
        yaml().serialize(root, out);
        return out.toString();
    }

    /** Writes a temp file next to {@code target} and moves it over the old one. */
    public static void writeAtomically(final Path target, final String content) throws IOException {
        final Path parent = target.toAbsolutePath().getParent();
        Files.createDirectories(parent);
        final Path temp = Files.createTempFile(parent, target.getFileName().toString(), ".tmp");
        try {
            Files.writeString(temp, content, StandardCharsets.UTF_8);
            try {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (final AtomicMoveNotSupportedException e) {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    static String firstLine(final @Nullable String text) {
        if (text == null) {
            return "unknown error";
        }
        final int newline = text.indexOf('\n');
        return newline < 0 ? text : text.substring(0, newline);
    }
}
