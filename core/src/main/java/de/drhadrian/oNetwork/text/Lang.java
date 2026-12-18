package de.drhadrian.oNetwork.text;

import de.drhadrian.oNetwork.api.text.Palette;
import de.drhadrian.oNetwork.config.ConfigFile;
import de.drhadrian.oNetwork.config.YamlFiles;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.Tag;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import net.kyori.adventure.text.minimessage.translation.MiniMessageTranslationStore;
import net.kyori.adventure.translation.GlobalTranslator;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Loads {@code lang/*.yml} into one {@link MiniMessageTranslationStore} named {@code onetwork:lang},
 * registered with the {@link GlobalTranslator}, so translatable messages render in each viewer's
 * language (German client: {@code de}, anything without its own file: English).
 *
 * <p>Admin-edited files survive updates: keys missing from a file are added from the bundled copy
 * (keeping the admin's values and comments). A value that isn't text, doesn't parse or uses an
 * unknown tag is replaced by the bundled default. Every such case is listed in {@link #problems()}
 * for the language-files health check.
 */
public final class Lang {

    /** The lang namespace: every key starts with {@code onetwork.}. */
    public static final String NAMESPACE = "onetwork";
    /** Languages shipped in the jar; English is the source of truth. */
    public static final List<String> BUNDLED = List.of("en", "de");

    /** An opening or closing tag; group 1 is the tag name (arguments after ':' are ignored). */
    private static final Pattern TAG = Pattern.compile("(?<!\\\\)</?!?([a-z0-9_#-]+)(?::[^>]*)?>", Pattern.CASE_INSENSITIVE);
    private static final Pattern FILE_NAME = Pattern.compile("([a-z]{2,3})(?:[_-]([a-z]{2}))?\\.yml", Pattern.CASE_INSENSITIVE);

    private final Path folder;
    private final Logger logger;
    private volatile @Nullable MiniMessageTranslationStore store;
    private volatile MiniMessage miniMessage = MiniMessage.miniMessage();
    private volatile List<String> problems = List.of();
    private volatile List<Locale> locales = List.of();

    /** @param folder the plugin folder; lang files live in its {@code lang/} */
    public Lang(final Path folder, final Logger logger) {
        this.folder = folder;
        this.logger = logger;
    }

    /** (Re)loads every language file and replaces the registered store. */
    public synchronized void load(final String prefixName) {
        final MiniMessage mm = miniMessage(prefixName);
        final MiniMessageTranslationStore fresh = MiniMessageTranslationStore.create(Key.key(NAMESPACE, "lang"), mm);
        fresh.defaultLocale(Locale.ENGLISH);
        final List<String> found = new ArrayList<>();
        final List<Locale> loaded = new ArrayList<>();
        final Path langFolder = this.folder.resolve("lang");
        final Map<String, Object> english = flatten(YamlFiles.values(bundled("en")));

        final List<Path> files = new ArrayList<>();
        try {
            Files.createDirectories(langFolder);
            for (final String language : BUNDLED) {
                final Path file = langFolder.resolve(language + ".yml");
                if (!Files.exists(file)) {
                    YamlFiles.writeAtomically(file, bundled(language));
                }
            }
            try (DirectoryStream<Path> stream = Files.newDirectoryStream(langFolder, "*.yml")) {
                stream.forEach(files::add);
            }
        } catch (final IOException e) {
            this.problem(found, "lang/ can't be read or created (" + e.getMessage() + "), using the bundled messages");
        }
        files.sort(null);
        for (final Path file : files) {
            final String fileName = file.getFileName().toString();
            final Matcher name = FILE_NAME.matcher(fileName);
            if (!name.matches()) {
                this.problem(found, "lang/" + fileName + ": the file name is not a language code (like en.yml or pt_BR.yml), skipped");
                continue;
            }
            final Locale locale = name.group(2) == null
                ? Locale.of(name.group(1).toLowerCase(Locale.ROOT))
                : Locale.of(name.group(1).toLowerCase(Locale.ROOT), name.group(2).toUpperCase(Locale.ROOT));
            if (loaded.contains(locale)) {
                this.problem(found, "lang/" + fileName + ": another file already provides " + locale + ", skipped");
                continue;
            }
            final String code = locale.getCountry().isEmpty() ? locale.getLanguage() : locale.getLanguage() + "_" + locale.getCountry();
            final String defaultsText = BUNDLED.contains(code) ? bundled(code) : bundled("en");
            this.loadFile(file, locale, defaultsText, english, mm, fresh, found);
            loaded.add(locale);
        }
        if (!loaded.contains(Locale.ENGLISH)) {
            // en.yml couldn't be used: English must still work, so register the bundled copy.
            this.registerAll(english, english, english, Locale.ENGLISH, "lang/en.yml (bundled)", mm, fresh, found);
            loaded.add(Locale.ENGLISH);
        }
        this.unload();
        GlobalTranslator.translator().addSource(fresh);
        this.store = fresh;
        this.miniMessage = mm;
        this.problems = List.copyOf(found);
        this.locales = List.copyOf(loaded);
    }

    private void loadFile(final Path file, final Locale locale, final String defaultsText, final Map<String, Object> english,
                          final MiniMessage mm, final MiniMessageTranslationStore target, final List<String> found) {
        final String label = "lang/" + file.getFileName();
        final Map<String, Object> defaults = flatten(YamlFiles.values(defaultsText));
        final YamlFiles.Loaded loaded;
        try {
            loaded = YamlFiles.load(file, defaultsText, Set.of());
        } catch (final IOException e) {
            this.problem(found, label + " can't be read (" + e.getMessage() + "), using the bundled messages");
            this.registerAll(defaults, defaults, english, locale, label, mm, target, found);
            return;
        }
        if (loaded.unreadable() != null) {
            // Never overwrite a file we couldn't read: the admin's text would be lost.
            this.problem(found, label + " can't be read (" + loaded.unreadable() + "), using the bundled messages");
            this.registerAll(defaults, defaults, english, locale, label, mm, target, found);
            return;
        }
        if (!loaded.added().isEmpty()) {
            this.problem(found, label + ": added " + loaded.added().size() + " missing " + (loaded.added().size() == 1 ? "key" : "keys")
                + " from the bundled file: " + String.join(", ", loaded.added()));
        }
        if (loaded.notSaved() != null) {
            this.problem(found, label + ": the file couldn't be updated (" + loaded.notSaved() + "); the bundled defaults are used for missing keys");
        }
        this.registerAll(flatten(loaded.values()), defaults, english, locale, label, mm, target, found);
    }

    private void registerAll(final Map<String, Object> values, final Map<String, Object> defaults, final Map<String, Object> english,
                             final Locale locale, final String label, final MiniMessage mm,
                             final MiniMessageTranslationStore target, final List<String> found) {
        final String prefix = NAMESPACE + ".";
        for (final Map.Entry<String, Object> entry : english.entrySet()) {
            final String key = entry.getKey();
            if (!key.startsWith(prefix)) {
                continue;
            }
            final String fallback = defaults.get(key) instanceof final String s ? s : String.valueOf(entry.getValue());
            final Object raw = values.get(key);
            String value = raw instanceof final String s ? s : fallback;
            if (raw != null && !(raw instanceof String)) {
                this.problem(found, label + ": " + key + " is not text, using the default");
            } else if (raw != null) {
                final String reason = invalidReason(mm, value, fallback);
                if (reason != null) {
                    this.problem(found, label + ": " + key + " " + reason + ", using the default");
                    value = fallback;
                }
            }
            target.register(key, locale, value);
        }
    }

    /** Why a value can't be used, or null if it's fine. Arguments are the tags the default uses. */
    public static @Nullable String invalidReason(final MiniMessage mm, final String value, final String fallback) {
        final Set<String> arguments = new HashSet<>();
        final Matcher defaultTags = TAG.matcher(fallback);
        while (defaultTags.find()) {
            final String tag = defaultTags.group(1).toLowerCase(Locale.ROOT);
            if (!mm.tags().has(tag)) {
                arguments.add(tag);
            }
        }
        final Matcher tags = TAG.matcher(value);
        while (tags.find()) {
            final String tag = tags.group(1).toLowerCase(Locale.ROOT);
            if (!mm.tags().has(tag) && !arguments.contains(tag)) {
                return "uses the unknown tag <" + tag + ">";
            }
        }
        final TagResolver.Builder placeholders = TagResolver.builder();
        for (final String argument : arguments) {
            placeholders.tag(argument, Tag.selfClosingInserting(Component.empty()));
        }
        try {
            mm.deserialize(value, placeholders.build());
            return null;
        } catch (final RuntimeException e) {
            final String message = e.getMessage() == null ? e.toString() : e.getMessage().lines().findFirst().orElse("");
            return "doesn't parse (" + message + ")";
        }
    }

    /** The MiniMessage instance with the standard tags and the palette (incl. {@code <prefix>}). */
    public static MiniMessage miniMessage(final String prefixName) {
        return MiniMessage.builder().tags(TagResolver.resolver(TagResolver.standard(), Palette.tags(prefixName))).build();
    }

    private void problem(final List<String> found, final String message) {
        found.add(message);
        this.logger.warn(message);
    }

    /** Removes the store from the global translator (on reload and shutdown). */
    public synchronized void unload() {
        final MiniMessageTranslationStore old = this.store;
        if (old != null) {
            GlobalTranslator.translator().removeSource(old);
            this.store = null;
        }
    }

    /** The MiniMessage instance with the standard and palette tags. */
    public MiniMessage miniMessage() {
        return this.miniMessage;
    }

    /** Problems found by the last load: missing keys added, invalid values replaced, unreadable files. */
    public List<String> problems() {
        return this.problems;
    }

    /** Locales registered by the last load. */
    public List<Locale> locales() {
        return this.locales;
    }

    /** The text of a bundled lang file. */
    public static String bundled(final String language) {
        return ConfigFile.bundled(Lang.class, "lang/" + language + ".yml");
    }

    /** Nested sections → dotted leaf keys ({@code onetwork.common.no-permission}). */
    public static Map<String, Object> flatten(final Map<String, Object> values) {
        final Map<String, Object> result = new LinkedHashMap<>();
        flatten("", values, result);
        return result;
    }

    private static void flatten(final String prefix, final Map<?, ?> values, final Map<String, Object> result) {
        for (final Map.Entry<?, ?> entry : values.entrySet()) {
            final String key = prefix.isEmpty() ? String.valueOf(entry.getKey()) : prefix + "." + entry.getKey();
            if (entry.getValue() instanceof final Map<?, ?> section) {
                flatten(key, section, result);
            } else if (entry.getValue() != null) {
                result.put(key, entry.getValue());
            }
        }
    }
}
