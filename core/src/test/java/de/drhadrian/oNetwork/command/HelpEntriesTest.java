package de.drhadrian.oNetwork.command;

import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.tree.LiteralCommandNode;
import com.velocitypowered.api.command.BrigadierCommand;
import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.permission.Tristate;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HelpEntriesTest {

    /** A command source with exactly these permissions (everything else undefined, as without LuckPerms). */
    static CommandSource source(final String... permissions) {
        final Set<String> granted = Set.of(permissions);
        return new CommandSource() {
            @Override
            public Tristate getPermissionValue(final String permission) {
                return granted.contains(permission) ? Tristate.TRUE : Tristate.UNDEFINED;
            }
        };
    }

    private static final LiteralCommandNode<CommandSource> FALLBACK = BrigadierCommand.literalArgumentBuilder("fallback")
        .then(BrigadierCommand.literalArgumentBuilder("status").requires(s -> s.hasPermission("onetwork.fallback.status")))
        .then(BrigadierCommand.literalArgumentBuilder("test").requires(s -> s.hasPermission("onetwork.fallback.test"))
            .then(BrigadierCommand.requiredArgumentBuilder("player", StringArgumentType.word())))
        .build();

    @Test
    void onlyWhatTheSenderMayUseIsListed() {
        final List<NetworkCommand.HelpEntry> entries = NetworkCommand.helpEntries(source(Permissions.HELP, "onetwork.fallback.test"), List.of(FALLBACK));
        assertEquals(List.of("help", "fallback test <player>"), entries.stream().map(NetworkCommand.HelpEntry::usage).toList());
        assertEquals("fallback test ", entries.get(1).suggestion());
        assertEquals("onetwork.fallback.description.test", entries.get(1).descriptionKey());
    }

    @Test
    void everythingIsListedForStaffWithAllPermissions() {
        final List<String> all = new java.util.ArrayList<>(Permissions.ALL);
        all.add("onetwork.fallback.status");
        all.add("onetwork.fallback.test");
        final List<NetworkCommand.HelpEntry> entries = NetworkCommand.helpEntries(source(all.toArray(String[]::new)), List.of(FALLBACK));
        assertEquals(23, entries.size());
    }

    @Test
    void nothingIsGrantedByDefault() {
        final CommandSource nobody = source();
        assertFalse(Permissions.any(nobody));
        assertEquals(List.of(), NetworkCommand.helpEntries(nobody, List.of(FALLBACK)));
        assertTrue(Permissions.any(source(Permissions.STATUS)));
    }
}
