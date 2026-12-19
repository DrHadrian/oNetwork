package de.drhadrian.oNetwork.api.network;

import net.kyori.adventure.text.Component;

import java.util.Locale;
import java.util.Optional;

/**
 * Supplies a line for the server-list MOTD (second line). The core asks every provider, highest priority
 * first, and shows the first line given; 1.1's state line is one provider, maintenance adds its own.
 */
public interface MotdProvider {

    /** Higher is asked first. The core's state line has priority 0. */
    int priority();

    /** The line to show now, or empty to let the next provider decide. Called on ping threads: must be fast. */
    Optional<Component> line(Locale locale);
}
