package de.drhadrian.oNetwork.api.text;

import com.velocitypowered.api.command.CommandSource;
import net.kyori.adventure.text.Component;

import java.util.Locale;

/** Rendering and sending messages in the viewer's language. Safe from any thread. */
public interface Texts {

    /** The viewer's language: a player's client language (the default locale until it is known), English for the console. */
    Locale locale(CommandSource viewer);

    /** Renders the translatable parts of {@code message} for {@code locale}. */
    Component render(Component message, Locale locale);

    /** Renders {@code message} for the viewer's language and sends it. */
    void send(CommandSource viewer, Component message);

    /** The English plain text of {@code message}, for logs. */
    String plain(Component message);

    /** The name in the chat prefix ({@code prefix-name} in config.yml), e.g. for the title line of a disconnect screen. */
    String prefixName();

    /** Formatting of numbers, durations and dates for a locale. */
    Format format();
}
