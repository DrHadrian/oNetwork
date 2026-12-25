package de.drhadrian.oNetwork.module.join;

import java.util.List;

/** Permissions of the join module (false unless granted). Target permissions are set by admins in its config. */
public final class Permissions {

    /** {@code /network join status}. */
    public static final String STATUS = "onetwork.join.status";
    /** Everything of the join module (resolved by LuckPerms). */
    public static final String WILDCARD = "onetwork.join.*";

    /** Every concrete permission of the module. */
    public static final List<String> ALL = List.of(STATUS);

    private Permissions() {
    }
}
