package de.drhadrian.oNetwork.api.network;

import org.jspecify.annotations.Nullable;

/**
 * A registered state source (the later maintenance module): what it sets wins over every other source
 * (rule 1 of the state rules) until it clears it. Several sources: the higher priority wins.
 */
public interface StateSource {

    /** Sets {@code state} on a server or a whole group. */
    void set(String serverOrGroup, ServerState state, @Nullable String note);

    /** Removes what this source set on a server or group. */
    void clear(String serverOrGroup);
}
