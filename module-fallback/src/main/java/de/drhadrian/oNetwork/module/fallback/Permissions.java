package de.drhadrian.oNetwork.module.fallback;

import java.util.List;

/** Permissions of the fallback module (false unless granted). */
public final class Permissions {

    /** {@code /network fallback status}. */
    public static final String STATUS = "onetwork.fallback.status";
    /** {@code /network fallback test <player>}: moves the player as if their server restarted. */
    public static final String TEST = "onetwork.fallback.test";
    /** Everything of the fallback module (resolved by LuckPerms). */
    public static final String WILDCARD = "onetwork.fallback.*";

    /** Every concrete permission of the module. */
    public static final List<String> ALL = List.of(STATUS, TEST);

    private Permissions() {
    }
}
