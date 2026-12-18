package de.drhadrian.oNetwork.core;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/** Typed services between modules; each belongs to the module that provided it. Thread-safe. */
public final class ServiceRegistry {

    private record Provided(String owner, Object service) {
    }

    private final Map<Class<?>, Provided> services = new ConcurrentHashMap<>();

    /** @throws IllegalStateException if another module already provides {@code type} */
    public <T> void provide(final String owner, final Class<T> type, final T service) {
        if (!type.isInstance(service)) {
            throw new IllegalArgumentException(service + " is not a " + type.getName());
        }
        final Provided before = this.services.putIfAbsent(type, new Provided(owner, service));
        if (before != null && !before.owner().equals(owner)) {
            throw new IllegalStateException(type.getSimpleName() + " is already provided by module " + before.owner());
        }
        if (before != null) {
            this.services.put(type, new Provided(owner, service));
        }
    }

    public <T> Optional<T> get(final Class<T> type) {
        final Provided provided = this.services.get(type);
        return provided == null ? Optional.empty() : Optional.of(type.cast(provided.service()));
    }

    /** Removes every service {@code owner} provided. */
    public void removeAll(final String owner) {
        this.services.values().removeIf(provided -> provided.owner().equals(owner));
    }

    /** How many services {@code owner} provides (status and tests). */
    public int count(final String owner) {
        return (int) this.services.values().stream().filter(provided -> provided.owner().equals(owner)).count();
    }
}
