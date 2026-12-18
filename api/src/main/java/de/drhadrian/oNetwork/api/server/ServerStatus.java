package de.drhadrian.oNetwork.api.server;

import java.util.Collection;

/**
 * Reachability of backend servers, from pings in the background (never on the login path). Only
 * watched servers are pinged; a module's watches end with the module.
 */
public interface ServerStatus {

    /** Pings these Velocity server names from now on (added to what this module already watches). */
    void watch(Collection<String> servers);

    /** The last known state; {@link Reachability#unknown()} before the first ping or for unwatched servers. */
    Reachability of(String server);

    /** Whether Velocity has a server with this name (velocity.toml {@code [servers]}). */
    boolean registered(String server);
}
