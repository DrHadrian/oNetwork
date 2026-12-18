package de.drhadrian.oNetwork.api.storage;

import java.util.concurrent.CompletableFuture;

/**
 * The core's shared storage, as modules will see it: repositories with an asynchronous API, tables and
 * files prefixed with the module's id ({@code return_…}), YAML/SQLite/MySQL backends with migration.
 *
 * <p>Not available in oNetwork 1.0.0: no module keeps data yet, so {@code ModuleContext#storage()} is
 * always empty and the main config has no storage block. The {@code return} module brings the backends.
 */
public interface StorageService {

    /** The active backend. */
    StorageType type();

    /** Completes when the backend is open and its schema is current. */
    CompletableFuture<Void> ready();
}
