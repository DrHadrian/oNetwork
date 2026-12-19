package de.drhadrian.oNetwork.api.transfer;

import org.jspecify.annotations.Nullable;

import java.util.UUID;

/**
 * One player's transfer finished (for the metrics and alerts modules).
 *
 * @param from   the server they were on, or null
 * @param to     the server they went to (or should have)
 * @param reason why it failed or was skipped, or null
 */
public record TransferEvent(int transfer, UUID player, @Nullable String from, String to, TransferCause cause, Outcome outcome,
                            @Nullable String reason) {

    public enum Outcome { MOVED, FAILED, SKIPPED }
}
