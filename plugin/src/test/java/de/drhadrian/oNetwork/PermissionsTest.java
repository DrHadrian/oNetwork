package de.drhadrian.oNetwork;

import com.mojang.brigadier.tree.CommandNode;
import com.mojang.brigadier.tree.LiteralCommandNode;
import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.permission.Tristate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/** Every permission is a constant, documented in the README, and false unless granted. */
class PermissionsTest {

    static final List<Class<?>> PERMISSION_CLASSES = List.of(
        de.drhadrian.oNetwork.command.Permissions.class,
        de.drhadrian.oNetwork.module.join.Permissions.class,
        de.drhadrian.oNetwork.module.fallback.Permissions.class);

    private static final Pattern CONCRETE = Pattern.compile("onetwork\\.(command|admin|join|fallback)\\.[a-z-]+(\\.[a-z-]+)?");
    private static final Pattern WILDCARD = Pattern.compile("onetwork(\\.(command|admin|join|fallback)(\\.[a-z-]+)?)?\\.\\*");

    @TempDir
    Path folder;

    private static List<String> constants() throws IllegalAccessException {
        final List<String> result = new ArrayList<>();
        for (final Class<?> type : PERMISSION_CLASSES) {
            for (final Field field : type.getFields()) {
                if (Modifier.isStatic(field.getModifiers()) && field.getType() == String.class) {
                    result.add((String) field.get(null));
                }
            }
        }
        return result;
    }

    @Test
    void everyPermissionFollowsTheSchemeAndIsInTheReadme() throws Exception {
        final String readme = Files.readString(Path.of("README.md"), StandardCharsets.UTF_8);
        final List<String> problems = new ArrayList<>();
        for (final String permission : constants()) {
            if (!CONCRETE.matcher(permission).matches() && !WILDCARD.matcher(permission).matches()) {
                problems.add(permission + " doesn't follow onetwork.<area>.<action>");
            }
            if (!readme.contains("`" + permission + "`")) {
                problems.add(permission + " is not in the README");
            }
        }
        assertEquals(List.of(), problems);
    }

    @Test
    void nothingIsGrantedByDefault() throws Exception {
        final CommandSource nobody = new CommandSource() {
            @Override
            public Tristate getPermissionValue(final String permission) {
                return Tristate.UNDEFINED;
            }
        };
        assertFalse(de.drhadrian.oNetwork.command.Permissions.any(nobody));
        for (final LiteralCommandNode<CommandSource> subtree : Modules.enabledSubtrees(this.folder)) {
            assertFalse(subtree.canUse(nobody), subtree.getLiteral());
            for (final CommandNode<CommandSource> child : subtree.getChildren()) {
                assertFalse(child.canUse(nobody), subtree.getLiteral() + " " + child.getName());
            }
        }
    }
}
