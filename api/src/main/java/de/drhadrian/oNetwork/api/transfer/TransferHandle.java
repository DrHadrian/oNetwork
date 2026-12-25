package de.drhadrian.oNetwork.api.transfer;

import java.util.concurrent.CompletableFuture;

/** A running or finished transfer. */
public interface TransferHandle {

    /** Short id for /network send cancel. */
    int id();

    TransferCause cause();

    String target();

    TransferProgress progress();

    /** Stops the remaining waves; players not moved yet stay where they are. */
    void cancel();

    /** Completes with the final progress (also when cancelled). */
    CompletableFuture<TransferProgress> completion();
}
