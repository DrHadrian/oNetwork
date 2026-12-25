package de.drhadrian.oNetwork.api.text;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.ComponentLike;

/**
 * Builds lang messages: a translatable component rendered in each viewer's language. Arguments are
 * passed with {@link net.kyori.adventure.text.minimessage.translation.Argument}.
 */
public final class Msg {

    private Msg() {
    }

    /** Translatable message with the base text colour applied. */
    public static Component of(final String key, final ComponentLike... args) {
        return Component.translatable(key, args).color(Palette.TEXT);
    }
}
