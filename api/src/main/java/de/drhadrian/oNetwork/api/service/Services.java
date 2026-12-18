package de.drhadrian.oNetwork.api.service;

import java.util.Optional;

/**
 * Typed services modules offer each other. A service belongs to the module that provided it and
 * disappears when that module is disabled: a module that needs it declares the dependency (it is then
 * disabled first), a module that can live without it handles {@link Optional#empty()}.
 */
public interface Services {

    /** Offers {@code service} as {@code type}; one provider per type. */
    <T> void provide(Class<T> type, T service);

    <T> Optional<T> get(Class<T> type);
}
