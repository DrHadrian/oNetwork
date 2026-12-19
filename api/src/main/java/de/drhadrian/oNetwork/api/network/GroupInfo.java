package de.drhadrian.oNetwork.api.network;

import java.util.List;

/**
 * A group of servers from the main config.
 *
 * @param name        lowercase id, used in commands and module configs
 * @param role        hub, game or event
 * @param displayName what players see ("M4U")
 * @param servers     Velocity server names, in config order (one or more; nothing assumes one)
 * @param versions    the versions the group accepts
 */
public record GroupInfo(String name, Role role, String displayName, List<String> servers, VersionRule versions) {

    public GroupInfo {
        servers = List.copyOf(servers);
    }
}
