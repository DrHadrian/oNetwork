package de.drhadrian.oNetwork.text;

import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.proxy.Player;
import de.drhadrian.oNetwork.api.text.Format;
import de.drhadrian.oNetwork.api.text.Texts;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import net.kyori.adventure.translation.GlobalTranslator;

import java.time.ZoneId;
import java.util.Locale;

/**
 * Renders translatable messages for the viewer's language before sending, so players get their
 * client language and the console English plain text, whatever the proxy does with translatables itself.
 */
public final class TextsImpl implements Texts {

    private final Format format = new Format(Lang.NAMESPACE, ZoneId.systemDefault());
    private volatile Locale defaultLocale = Locale.ENGLISH;
    private volatile String prefixName = "Network";

    /** The language used for players whose client language isn't known yet. */
    public Locale defaultLocale() {
        return this.defaultLocale;
    }

    public void defaultLocale(final Locale locale) {
        this.defaultLocale = locale;
    }

    /** The prefix name from config.yml. */
    public void prefixName(final String name) {
        this.prefixName = name;
    }

    @Override
    public String prefixName() {
        return this.prefixName;
    }

    @Override
    public Locale locale(final CommandSource viewer) {
        if (viewer instanceof final Player player) {
            final Locale locale = player.getEffectiveLocale();
            return locale == null ? this.defaultLocale : locale;
        }
        return Locale.ENGLISH;
    }

    @Override
    public Component render(final Component message, final Locale locale) {
        return GlobalTranslator.render(message, locale);
    }

    /** Players get the rendered message; the console gets its English plain text (no colours). */
    @Override
    public void send(final CommandSource viewer, final Component message) {
        if (viewer instanceof Player) {
            viewer.sendMessage(this.render(message, this.locale(viewer)));
        } else {
            viewer.sendMessage(Component.text(this.plain(message)));
        }
    }

    @Override
    public String plain(final Component message) {
        return PlainTextComponentSerializer.plainText().serialize(this.render(message, Locale.ENGLISH));
    }

    @Override
    public Format format() {
        return this.format;
    }
}
