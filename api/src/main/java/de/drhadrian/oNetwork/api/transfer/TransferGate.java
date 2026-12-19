package de.drhadrian.oNetwork.api.transfer;

import com.velocitypowered.api.proxy.Player;
import org.jspecify.annotations.Nullable;

/**
 * Asked by {@code join} and by every transfer before a player is put on a group: the queue and maintenance
 * modules plug in here. Called on network threads: must be fast and must not block.
 */
public interface TransferGate {

    /**
     * @param group  the target group, or null when the server is in no group
     * @param server the server the player would go to
     */
    GateDecision check(Player player, @Nullable String group, String server, TransferCause cause);
}
