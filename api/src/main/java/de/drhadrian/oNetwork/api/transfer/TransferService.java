package de.drhadrian.oNetwork.api.transfer;

import com.velocitypowered.api.proxy.Player;

import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * Moves players in waves, respecting each target's capacity, the players' versions and the gates. Used by
 * {@code fallback}, {@code /network send}, the return and later the queue. Transfers started through a
 * module's context are cancelled when the module stops.
 */
public interface TransferService {

    TransferHandle move(TransferRequest request);

    Optional<TransferHandle> handle(int id);

    /** Transfers still running. */
    List<TransferHandle> active();

    /** Adds a gate (queue, maintenance). */
    void addGate(TransferGate gate);

    /** Asks every gate about putting {@code player} on {@code server}; the first non-allow answer wins. */
    GateDecision check(Player player, String server, TransferCause cause);

    /**
     * Takes a player out of every transfer that hasn't handled them yet (counted as skipped). The fallback
     * module calls it when it moves a kicked player itself, so nobody is moved or counted twice.
     *
     * @return whether a transfer still had the player
     */
    boolean withdraw(java.util.UUID player);

    /** Players per wave (one wave per second) right now; the adaptive rate may be below the configured one. */
    int playersPerSecond();

    /** Called for every player's outcome. */
    void onTransfer(Consumer<TransferEvent> listener);
}
