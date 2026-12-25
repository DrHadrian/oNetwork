package de.drhadrian.oNetwork.api.transfer;

import org.jspecify.annotations.Nullable;

/**
 * Where a transfer stands.
 *
 * @param total     players in the request
 * @param moved     arrived on a target
 * @param failed    couldn't be moved (refused, full, no server that takes their version)
 * @param skipped   left the network, or already on the target
 * @param remaining not handled yet
 * @param cancelled cancelled (by staff, or because the module that started it stopped)
 * @param note      what happened on the way, e.g. "m4u went down: the rest went to lobby", or null
 */
public record TransferProgress(int total, int moved, int failed, int skipped, int remaining, boolean cancelled,
                               @Nullable String note) {

    public boolean done() {
        return this.remaining == 0 || this.cancelled;
    }
}
