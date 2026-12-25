package de.drhadrian.oNetwork.api.module;

import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * What a module is.
 *
 * @param id           lowercase, one word, fixed forever: it names the folder, permissions, commands and lang keys
 * @param name         display name for staff ("Join")
 * @param description  one English sentence for {@code /network module list} and the console
 * @param version      the module's own version
 * @param dependencies ids of the modules it needs; it starts after them and stops before them
 */
public record ModuleInfo(String id, String name, String description, String version, List<String> dependencies) {

    /** Allowed module ids. */
    public static final Pattern ID = Pattern.compile("[a-z]{2,32}");

    public ModuleInfo {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(description, "description");
        Objects.requireNonNull(version, "version");
        if (!ID.matcher(id).matches()) {
            throw new IllegalArgumentException("module id must be 2-32 lowercase letters: " + id);
        }
        dependencies = List.copyOf(dependencies);
        for (final String dependency : dependencies) {
            if (!ID.matcher(dependency).matches()) {
                throw new IllegalArgumentException("module " + id + " names an invalid dependency id: " + dependency);
            }
        }
        if (dependencies.contains(id)) {
            throw new IllegalArgumentException("module " + id + " depends on itself");
        }
    }
}
