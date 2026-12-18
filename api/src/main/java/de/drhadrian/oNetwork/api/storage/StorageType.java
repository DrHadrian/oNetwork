package de.drhadrian.oNetwork.api.storage;

/** The storage backends the core will offer once a module keeps data (Paper skill §10.2). */
public enum StorageType {
    YAML("YAML"),
    SQLITE("SQLite"),
    MYSQL("MySQL/MariaDB");

    private final String displayName;

    StorageType(final String displayName) {
        this.displayName = displayName;
    }

    public String displayName() {
        return this.displayName;
    }
}
