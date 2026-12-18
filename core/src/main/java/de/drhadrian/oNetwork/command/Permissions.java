package de.drhadrian.oNetwork.command;

import com.velocitypowered.api.command.CommandSource;

import java.util.List;

/**
 * The core's permissions. Velocity has no permission declarations: every node is false unless a
 * permissions plugin (LuckPerms) grants it, also for "undefined". Modules have their own
 * {@code Permissions} classes ({@code onetwork.<module>.<action>}).
 */
public final class Permissions {

    public static final String HELP = "onetwork.command.help";
    public static final String INFO = "onetwork.command.info";
    public static final String VERSION = "onetwork.admin.version";
    public static final String RELOAD = "onetwork.admin.reload";
    public static final String STATUS = "onetwork.admin.status";
    /** {@code /network module list|enable|disable|reload}. */
    public static final String MODULE = "onetwork.admin.module";

    /** Wildcards (resolved by LuckPerms): all player commands, all admin commands, everything. */
    public static final String COMMAND_WILDCARD = "onetwork.command.*";
    public static final String ADMIN_WILDCARD = "onetwork.admin.*";
    public static final String WILDCARD = "onetwork.*";

    /** Every concrete core permission (no wildcards). */
    public static final List<String> ALL = List.of(HELP, INFO, VERSION, RELOAD, STATUS, MODULE);

    private Permissions() {
    }

    /** Whether {@code source} has at least one concrete core permission. */
    public static boolean any(final CommandSource source) {
        return ALL.stream().anyMatch(source::hasPermission);
    }
}
