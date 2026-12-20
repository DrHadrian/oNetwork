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
    /** {@code /network servers}: every group and server with its state. */
    public static final String SERVERS = "onetwork.admin.servers";
    /** {@code /network send player <player> <target>}. */
    public static final String SEND_PLAYER = "onetwork.admin.send.player";
    /** {@code /network send server <server> <target>}. */
    public static final String SEND_SERVER = "onetwork.admin.send.server";
    /** {@code /network send group <group> <target>}. */
    public static final String SEND_GROUP = "onetwork.admin.send.group";
    /** {@code /network send all <target>}. */
    public static final String SEND_ALL = "onetwork.admin.send.all";
    /** {@code /network start <server|group>} (Pelican). */
    public static final String START = "onetwork.admin.start";
    /** {@code /network restart <server|group> <time> [reason]} and {@code /network restart cancel <server|group>}. */
    public static final String RESTART = "onetwork.admin.restart";
    /** {@code /network stop <server|group> <time> [reason]} and {@code /network stop cancel <server|group>}. */
    public static final String STOP = "onetwork.admin.stop";

    /** Wildcards (resolved by LuckPerms): all player commands, all admin commands, everything. */
    public static final String COMMAND_WILDCARD = "onetwork.command.*";
    public static final String ADMIN_WILDCARD = "onetwork.admin.*";
    public static final String WILDCARD = "onetwork.*";
    /** Every kind of {@code /network send}. */
    public static final String SEND_WILDCARD = "onetwork.admin.send.*";

    /** Every concrete core permission (no wildcards). */
    public static final List<String> ALL = List.of(HELP, INFO, VERSION, RELOAD, STATUS, MODULE, SERVERS, SEND_PLAYER, SEND_SERVER, SEND_GROUP, SEND_ALL, START, RESTART, STOP);

    private Permissions() {
    }

    /** The send permissions (any of them shows {@code /network send}, its status and cancel). */
    public static final List<String> SEND = List.of(SEND_PLAYER, SEND_SERVER, SEND_GROUP, SEND_ALL);

    /** Whether {@code source} has at least one concrete core permission. */
    public static boolean any(final CommandSource source) {
        return ALL.stream().anyMatch(source::hasPermission);
    }
}
