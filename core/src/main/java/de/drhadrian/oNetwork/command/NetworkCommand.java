package de.drhadrian.oNetwork.command;

import de.drhadrian.oNetwork.bridge.BridgeMessage;
import com.mojang.brigadier.Command;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import com.mojang.brigadier.tree.ArgumentCommandNode;
import com.mojang.brigadier.tree.CommandNode;
import com.mojang.brigadier.tree.LiteralCommandNode;
import com.velocitypowered.api.command.BrigadierCommand;
import com.velocitypowered.api.command.CommandSource;
import de.drhadrian.oNetwork.ONetworkCore;
import de.drhadrian.oNetwork.api.text.Msg;
import de.drhadrian.oNetwork.api.text.Palette;
import de.drhadrian.oNetwork.core.ModuleRegistry;
import de.drhadrian.oNetwork.health.HealthReport;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.minimessage.translation.Argument;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Predicate;

/**
 * Builds {@code /network}: the core's subcommands plus the subtrees of the enabled modules. Rebuilt
 * and registered again whenever a module adds or removes its subtree.
 */
public final class NetworkCommand {

    /** The root command's name. */
    public static final String ROOT = "network";

    /** One line of the help list. */
    record HelpEntry(String usage, String suggestion, String descriptionKey) {
    }

    private final ONetworkCore core;

    public NetworkCommand(final ONetworkCore core) {
        this.core = core;
    }

    public BrigadierCommand build(final List<LiteralCommandNode<CommandSource>> moduleNodes) {
        final List<LiteralCommandNode<CommandSource>> modules = List.copyOf(moduleNodes);
        final LiteralArgumentBuilder<CommandSource> root = BrigadierCommand.literalArgumentBuilder(ROOT)
            .requires(source -> Permissions.any(source) || modules.stream().anyMatch(node -> node.canUse(source)))
            .executes(ctx -> this.run(ctx, () -> {
                if (ctx.getSource().hasPermission(Permissions.HELP)) {
                    this.help(ctx.getSource(), modules);
                } else {
                    this.send(ctx.getSource(), Msg.of("onetwork.common.no-permission"));
                }
            }))
            .then(literal("help", Permissions.HELP).executes(ctx -> this.run(ctx, () -> this.help(ctx.getSource(), modules))))
            .then(literal("info", Permissions.INFO).executes(ctx -> this.run(ctx, () -> this.info(ctx.getSource()))))
            .then(literal("version", Permissions.VERSION).executes(ctx -> this.run(ctx, () -> this.version(ctx.getSource()))))
            .then(literal("reload", Permissions.RELOAD).executes(ctx -> this.run(ctx, () -> this.reload(ctx.getSource()))))
            .then(literal("status", Permissions.STATUS).executes(ctx -> this.run(ctx, () -> this.status(ctx.getSource()))))
            .then(literal("module", Permissions.MODULE)
                .executes(ctx -> this.run(ctx, () -> this.list(ctx.getSource())))
                .then(BrigadierCommand.literalArgumentBuilder("list").executes(ctx -> this.run(ctx, () -> this.list(ctx.getSource()))))
                .then(BrigadierCommand.literalArgumentBuilder("enable")
                    .then(BrigadierCommand.requiredArgumentBuilder("module", StringArgumentType.word())
                        .suggests(this.modules(state -> state != ModuleRegistry.State.ENABLED))
                        .executes(ctx -> this.run(ctx, () -> this.enable(ctx.getSource(), StringArgumentType.getString(ctx, "module"))))))
                .then(BrigadierCommand.literalArgumentBuilder("disable")
                    .then(BrigadierCommand.requiredArgumentBuilder("module", StringArgumentType.word())
                        .suggests(this.modules(state -> state != ModuleRegistry.State.DISABLED))
                        .executes(ctx -> this.run(ctx, () -> this.disable(ctx.getSource(), StringArgumentType.getString(ctx, "module"))))))
                .then(BrigadierCommand.literalArgumentBuilder("reload")
                    .then(BrigadierCommand.requiredArgumentBuilder("module", StringArgumentType.word())
                        .suggests(this.modules(state -> state == ModuleRegistry.State.ENABLED))
                        .executes(ctx -> this.run(ctx, () -> this.reloadModule(ctx.getSource(), StringArgumentType.getString(ctx, "module")))))));
        final NetworkActions actions = new NetworkActions(this.core, body -> {
            try {
                body.run();
            } catch (final RuntimeException | LinkageError e) {
                this.core.logger().error("A /network command failed", e);
            }
        });
        root.then(actions.servers()).then(actions.send()).then(actions.start())
            .then(actions.countdown(BridgeMessage.Action.RESTART)).then(actions.countdown(BridgeMessage.Action.STOP));
        for (final LiteralCommandNode<CommandSource> node : modules) {
            root.then(node);
        }
        return new BrigadierCommand(root);
    }

    private static LiteralArgumentBuilder<CommandSource> literal(final String name, final String permission) {
        return BrigadierCommand.literalArgumentBuilder(name).requires(source -> source.hasPermission(permission));
    }

    private SuggestionProvider<CommandSource> modules(final Predicate<ModuleRegistry.State> filter) {
        return (ctx, builder) -> {
            final String typed = builder.getRemainingLowerCase();
            for (final ModuleRegistry.Status status : this.core.registry().statuses()) {
                final String id = status.info().id();
                if (filter.test(status.state()) && id.startsWith(typed)) {
                    builder.suggest(id);
                }
            }
            return builder.buildFuture();
        };
    }

    /** Runs an executor; an unexpected error is logged and the sender gets {@code common.internal-error}. */
    private int run(final CommandContext<CommandSource> ctx, final Runnable body) {
        try {
            body.run();
        } catch (final RuntimeException | LinkageError e) {
            this.core.logger().error("/{} failed", ctx.getInput(), e);
            this.send(ctx.getSource(), Msg.of("onetwork.common.internal-error"));
        }
        return Command.SINGLE_SUCCESS;
    }

    private void send(final CommandSource source, final Component message) {
        this.core.texts().send(source, message);
    }

    // ---- help, info, version ----------------------------------------------------------------

    private void help(final CommandSource source, final List<LiteralCommandNode<CommandSource>> modules) {
        this.send(source, Msg.of("onetwork.common.help-header"));
        for (final HelpEntry entry : helpEntries(source, modules)) {
            final Component command = Component.text("/" + ROOT + " " + entry.usage(), Palette.PRIMARY)
                .clickEvent(ClickEvent.suggestCommand("/" + ROOT + " " + entry.suggestion()))
                .hoverEvent(HoverEvent.showText(Msg.of("onetwork.common.click-to-insert")));
            this.send(source, Msg.of("onetwork.common.help-line",
                Argument.component("command", command),
                Argument.component("description", Msg.of(entry.descriptionKey()))));
        }
    }

    /** The help lines {@code source} may use: the core's, then each module's subcommands. */
    static List<HelpEntry> helpEntries(final CommandSource source, final List<LiteralCommandNode<CommandSource>> modules) {
        final List<HelpEntry> entries = new ArrayList<>();
        addIf(entries, source, Permissions.HELP, new HelpEntry("help", "help", "onetwork.description.help"));
        addIf(entries, source, Permissions.INFO, new HelpEntry("info", "info", "onetwork.description.info"));
        addIf(entries, source, Permissions.VERSION, new HelpEntry("version", "version", "onetwork.description.version"));
        addIf(entries, source, Permissions.RELOAD, new HelpEntry("reload", "reload", "onetwork.description.reload"));
        addIf(entries, source, Permissions.STATUS, new HelpEntry("status", "status", "onetwork.description.status"));
        addIf(entries, source, Permissions.MODULE, new HelpEntry("module list", "module list", "onetwork.description.module-list"));
        addIf(entries, source, Permissions.MODULE, new HelpEntry("module enable <module>", "module enable ", "onetwork.description.module-enable"));
        addIf(entries, source, Permissions.MODULE, new HelpEntry("module disable <module>", "module disable ", "onetwork.description.module-disable"));
        addIf(entries, source, Permissions.MODULE, new HelpEntry("module reload <module>", "module reload ", "onetwork.description.module-reload"));
        addIf(entries, source, Permissions.SERVERS, new HelpEntry("servers", "servers", "onetwork.description.servers"));
        addIf(entries, source, Permissions.SEND_PLAYER, new HelpEntry("send player <player> <target>", "send player ", "onetwork.description.send-player"));
        addIf(entries, source, Permissions.SEND_SERVER, new HelpEntry("send server <server> <target>", "send server ", "onetwork.description.send-server"));
        addIf(entries, source, Permissions.SEND_GROUP, new HelpEntry("send group <group> <target>", "send group ", "onetwork.description.send-group"));
        addIf(entries, source, Permissions.SEND_ALL, new HelpEntry("send all <target>", "send all ", "onetwork.description.send-all"));
        if (Permissions.SEND.stream().anyMatch(source::hasPermission)) {
            entries.add(new HelpEntry("send status", "send status", "onetwork.description.send-status"));
            entries.add(new HelpEntry("send cancel <id>", "send cancel ", "onetwork.description.send-cancel"));
        }
        addIf(entries, source, Permissions.START, new HelpEntry("start <server|group>", "start ", "onetwork.description.start"));
        addIf(entries, source, Permissions.RESTART, new HelpEntry("restart <server|group> <time> [reason]", "restart ", "onetwork.description.restart"));
        addIf(entries, source, Permissions.RESTART, new HelpEntry("restart cancel <server|group>", "restart cancel ", "onetwork.description.restart-cancel"));
        addIf(entries, source, Permissions.STOP, new HelpEntry("stop <server|group> <time> [reason]", "stop ", "onetwork.description.stop"));
        addIf(entries, source, Permissions.STOP, new HelpEntry("stop cancel <server|group>", "stop cancel ", "onetwork.description.stop-cancel"));
        for (final LiteralCommandNode<CommandSource> module : modules) {
            for (final CommandNode<CommandSource> child : module.getChildren()) {
                if (child instanceof final LiteralCommandNode<CommandSource> literal && literal.canUse(source)) {
                    final String base = module.getLiteral() + " " + literal.getLiteral();
                    final StringBuilder usage = new StringBuilder(base);
                    CommandNode<CommandSource> next = literal;
                    while (next.getChildren().size() == 1 && next.getChildren().iterator().next() instanceof final ArgumentCommandNode<CommandSource, ?> argument) {
                        usage.append(" <").append(argument.getName()).append('>');
                        next = argument;
                    }
                    final String suggestion = usage.length() == base.length() ? base : base + " ";
                    entries.add(new HelpEntry(usage.toString(), suggestion,
                        "onetwork." + module.getLiteral() + ".description." + literal.getLiteral()));
                }
            }
        }
        return entries;
    }

    private static void addIf(final List<HelpEntry> entries, final CommandSource source, final String permission, final HelpEntry entry) {
        if (source.hasPermission(permission)) {
            entries.add(entry);
        }
    }

    private void info(final CommandSource source) {
        this.send(source, Msg.of("onetwork.about.line-1"));
        this.send(source, Msg.of("onetwork.about.line-2"));
        this.send(source, Msg.of("onetwork.common.info-footer",
            Argument.string("version", this.core.meta().version()),
            Argument.string("authors", String.join(", ", this.core.meta().authors()))));
    }

    private void version(final CommandSource source) {
        this.send(source, Msg.of("onetwork.common.version",
            Argument.string("plugin", this.core.meta().name()),
            Argument.string("version", this.core.meta().version()),
            Argument.string("server", this.core.proxy().getVersion().getName() + " " + this.core.proxy().getVersion().getVersion()),
            Argument.string("authors", String.join(", ", this.core.meta().authors()))));
    }

    // ---- reload and status --------------------------------------------------------------------

    private void reload(final CommandSource source) {
        final HealthReport report = this.core.reload();
        final long problems = report.warnings() + report.failed();
        if (problems == 0) {
            this.send(source, Msg.of("onetwork.common.reloaded"));
            return;
        }
        final Component command = Component.text("/" + ROOT + " status", Palette.PRIMARY)
            .clickEvent(ClickEvent.runCommand("/" + ROOT + " status"))
            .hoverEvent(HoverEvent.showText(Msg.of("onetwork.common.click-to-run")));
        this.send(source, Msg.of("onetwork.common.reloaded-with-problems",
            Argument.numeric("count", problems), Argument.component("command", command)));
    }

    private void status(final CommandSource source) {
        StatusView.send(this.core.texts(), source, this.core.report(false));
    }

    // ---- modules ------------------------------------------------------------------------------

    private void list(final CommandSource source) {
        this.send(source, Msg.of("onetwork.module.list-header"));
        for (final ModuleRegistry.Status status : this.core.registry().statuses()) {
            final String id = status.info().id();
            this.send(source, Msg.of("onetwork.module.list-line",
                Argument.string("module", id),
                Argument.string("version", status.info().version()),
                Argument.component("state", Msg.of("onetwork.module.state." + status.state().name().toLowerCase(Locale.ROOT))),
                Argument.component("about", Msg.of("onetwork." + id + ".about"))));
            if (!status.info().dependencies().isEmpty()) {
                this.send(source, Msg.of("onetwork.module.list-needs", Argument.string("modules", String.join(", ", status.info().dependencies()))));
            }
            if (status.reason() != null) {
                this.send(source, Msg.of("onetwork.module.list-reason", Argument.string("reason", status.reason())));
            }
        }
    }

    private void enable(final CommandSource source, final String id) {
        final ModuleRegistry.Outcome outcome = this.core.registry().enable(id);
        if (outcome.kind() == ModuleRegistry.Kind.DONE) {
            this.send(source, Msg.of("onetwork.module.enabled", Argument.string("module", id)));
            this.save(source, id, true);
            return;
        }
        this.answer(source, id, outcome, "onetwork.module.already-enabled");
    }

    private void disable(final CommandSource source, final String id) {
        final ModuleRegistry.Outcome outcome = this.core.registry().disable(id);
        if (outcome.kind() == ModuleRegistry.Kind.DONE) {
            this.send(source, Msg.of("onetwork.module.disabled", Argument.string("module", id)));
            this.save(source, id, false);
            return;
        }
        this.answer(source, id, outcome, "onetwork.module.already-disabled");
    }

    private void reloadModule(final CommandSource source, final String id) {
        final ModuleRegistry.Outcome outcome = this.core.registry().reload(id);
        if (outcome.kind() == ModuleRegistry.Kind.DONE) {
            this.send(source, Msg.of("onetwork.module.reloaded", Argument.string("module", id)));
            return;
        }
        this.answer(source, id, outcome, "onetwork.module.not-enabled");
    }

    private void save(final CommandSource source, final String id, final boolean enabled) {
        if (!this.core.saveModuleEnabled(id, enabled)) {
            this.send(source, Msg.of("onetwork.module.not-saved"));
        }
    }

    /** Replies to an outcome that isn't DONE; {@code alreadyKey} is the message for ALREADY. */
    private void answer(final CommandSource source, final String id, final ModuleRegistry.Outcome outcome, final String alreadyKey) {
        final Component message = switch (outcome.kind()) {
            case ALREADY -> Msg.of(alreadyKey, Argument.string("module", id));
            case UNKNOWN -> Msg.of("onetwork.module.unknown", Argument.string("module", id));
            case NEEDS -> Msg.of("onetwork.module.needs", Argument.string("module", id), Argument.string("modules", String.join(", ", outcome.modules())));
            case NEEDED_BY -> Msg.of("onetwork.module.needed-by", Argument.string("module", id), Argument.string("modules", String.join(", ", outcome.modules())));
            case FAILED -> Msg.of("onetwork.module.failed", Argument.string("module", id), Argument.string("reason", String.valueOf(outcome.reason())));
            case CYCLE -> Msg.of("onetwork.module.cycle", Argument.string("module", id), Argument.string("reason", String.valueOf(outcome.reason())));
            case DONE -> throw new IllegalStateException("DONE is answered by the caller");
        };
        this.send(source, message);
    }
}
