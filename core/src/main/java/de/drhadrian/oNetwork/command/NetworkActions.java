package de.drhadrian.oNetwork.command;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import com.velocitypowered.api.command.BrigadierCommand;
import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import de.drhadrian.oNetwork.ONetworkCore;
import de.drhadrian.oNetwork.api.network.GroupInfo;
import de.drhadrian.oNetwork.api.network.GroupSnapshot;
import de.drhadrian.oNetwork.api.network.ServerSnapshot;
import de.drhadrian.oNetwork.api.text.Msg;
import de.drhadrian.oNetwork.api.text.ServerStates;
import de.drhadrian.oNetwork.api.text.Texts;
import de.drhadrian.oNetwork.api.transfer.TransferCause;
import de.drhadrian.oNetwork.api.transfer.TransferHandle;
import de.drhadrian.oNetwork.api.transfer.TransferProgress;
import de.drhadrian.oNetwork.api.transfer.TransferRequest;
import de.drhadrian.oNetwork.bridge.BridgeCodec;
import de.drhadrian.oNetwork.bridge.BridgeMessage;
import de.drhadrian.oNetwork.bridge.BridgeService;
import de.drhadrian.oNetwork.bridge.BridgeSigner;
import de.drhadrian.oNetwork.pelican.PelicanClient;
import de.drhadrian.oNetwork.network.NetworkImpl;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.minimessage.translation.Argument;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * {@code /network servers}, {@code /network send …} and {@code /network restart …}: the core's commands
 * that act on groups and players (C7, N2).
 */
final class NetworkActions {

    private final ONetworkCore core;
    private final Consumer<Runnable> runner;

    /** @param runner runs a command body, catching and reporting unexpected errors */
    NetworkActions(final ONetworkCore core, final Consumer<Runnable> runner) {
        this.core = core;
        this.runner = runner;
    }

    private int run(final Runnable body) {
        this.runner.accept(body);
        return com.mojang.brigadier.Command.SINGLE_SUCCESS;
    }

    private Texts texts() {
        return this.core.texts();
    }

    private NetworkImpl network() {
        return this.core.network();
    }

    // ---- tree --------------------------------------------------------------------------------

    LiteralArgumentBuilder<CommandSource> servers() {
        return BrigadierCommand.literalArgumentBuilder("servers").requires(source -> source.hasPermission(Permissions.SERVERS))
            .executes(ctx -> this.run(() -> this.listServers(ctx.getSource())));
    }

    LiteralArgumentBuilder<CommandSource> send() {
        return BrigadierCommand.literalArgumentBuilder("send")
            .requires(source -> Permissions.SEND.stream().anyMatch(source::hasPermission))
            .executes(ctx -> this.run(() -> this.transfers(ctx.getSource())))
            .then(BrigadierCommand.literalArgumentBuilder("player").requires(source -> source.hasPermission(Permissions.SEND_PLAYER))
                .then(word("player").suggests(this.players())
                    .then(word("target").suggests(this.targets())
                        .executes(ctx -> this.run(() -> this.sendPlayer(ctx.getSource(), arg(ctx, "player"), arg(ctx, "target")))))))
            .then(BrigadierCommand.literalArgumentBuilder("server").requires(source -> source.hasPermission(Permissions.SEND_SERVER))
                .then(word("server").suggests(this.serverNames())
                    .then(word("target").suggests(this.targets())
                        .executes(ctx -> this.run(() -> this.sendFrom(ctx.getSource(), "server", arg(ctx, "server"), arg(ctx, "target")))))))
            .then(BrigadierCommand.literalArgumentBuilder("group").requires(source -> source.hasPermission(Permissions.SEND_GROUP))
                .then(word("group").suggests(this.groupNames())
                    .then(word("target").suggests(this.targets())
                        .executes(ctx -> this.run(() -> this.sendFrom(ctx.getSource(), "group", arg(ctx, "group"), arg(ctx, "target")))))))
            .then(BrigadierCommand.literalArgumentBuilder("all").requires(source -> source.hasPermission(Permissions.SEND_ALL))
                .then(word("target").suggests(this.targets())
                    .executes(ctx -> this.run(() -> this.sendFrom(ctx.getSource(), "all", "", arg(ctx, "target"))))))
            .then(BrigadierCommand.literalArgumentBuilder("status")
                .executes(ctx -> this.run(() -> this.transfers(ctx.getSource()))))
            .then(BrigadierCommand.literalArgumentBuilder("cancel")
                .then(BrigadierCommand.<Integer>requiredArgumentBuilder("id", IntegerArgumentType.integer(1))
                    .executes(ctx -> this.run(() -> this.cancel(ctx.getSource(), IntegerArgumentType.getInteger(ctx, "id"))))));
    }

    /** {@code /network start <server|group>}: Pelican only, no bridge. */
    LiteralArgumentBuilder<CommandSource> start() {
        return BrigadierCommand.literalArgumentBuilder("start").requires(source -> source.hasPermission(Permissions.START))
            .then(word("target").suggests(this.targets())
                .executes(ctx -> this.run(() -> this.start(ctx.getSource(), arg(ctx, "target")))));
    }

    /** {@code /network restart|stop <server|group> <time> [reason]} and {@code … cancel <server|group>}. */
    LiteralArgumentBuilder<CommandSource> countdown(final BridgeMessage.Action action) {
        final String permission = action == BridgeMessage.Action.STOP ? Permissions.STOP : Permissions.RESTART;
        return BrigadierCommand.literalArgumentBuilder(action.wire()).requires(source -> source.hasPermission(permission))
            .then(BrigadierCommand.literalArgumentBuilder("cancel")
                .then(word("target").suggests(this.targets())
                    .executes(ctx -> this.run(() -> this.cancelCountdown(ctx.getSource(), action, arg(ctx, "target"))))))
            .then(word("target").suggests(this.targets())
                .then(word("time").suggests((ctx, builder) -> {
                        for (final String example : List.of("30s", "1m", "5m", "15m")) {
                            if (example.startsWith(builder.getRemainingLowerCase())) {
                                builder.suggest(example);
                            }
                        }
                        return builder.buildFuture();
                    })
                    .executes(ctx -> this.run(() -> this.countdown(ctx.getSource(), action, arg(ctx, "target"), arg(ctx, "time"), null)))
                    .then(BrigadierCommand.<String>requiredArgumentBuilder("reason", StringArgumentType.greedyString())
                        .executes(ctx -> this.run(() -> this.countdown(ctx.getSource(), action, arg(ctx, "target"), arg(ctx, "time"),
                            arg(ctx, "reason")))))));
    }

    private static RequiredArgumentBuilder<CommandSource, String> word(final String name) {
        return BrigadierCommand.requiredArgumentBuilder(name, StringArgumentType.word());
    }

    private static String arg(final CommandContext<CommandSource> ctx, final String name) {
        return StringArgumentType.getString(ctx, name);
    }

    private SuggestionProvider<CommandSource> players() {
        return (ctx, builder) -> {
            final String typed = builder.getRemainingLowerCase();
            this.core.proxy().getAllPlayers().stream().map(Player::getUsername)
                .filter(name -> name.toLowerCase(Locale.ROOT).startsWith(typed)).sorted().limit(50).forEach(builder::suggest);
            return builder.buildFuture();
        };
    }

    private SuggestionProvider<CommandSource> groupNames() {
        return (ctx, builder) -> {
            final String typed = builder.getRemainingLowerCase();
            this.network().groups().stream().map(GroupInfo::name).filter(name -> name.startsWith(typed)).forEach(builder::suggest);
            return builder.buildFuture();
        };
    }

    private SuggestionProvider<CommandSource> serverNames() {
        return (ctx, builder) -> {
            final String typed = builder.getRemainingLowerCase();
            this.core.proxy().getAllServers().stream().map(server -> server.getServerInfo().getName())
                .filter(name -> name.toLowerCase(Locale.ROOT).startsWith(typed)).sorted().forEach(builder::suggest);
            return builder.buildFuture();
        };
    }

    /** Groups first, then servers that aren't a group's name. */
    private SuggestionProvider<CommandSource> targets() {
        return (ctx, builder) -> {
            final String typed = builder.getRemainingLowerCase();
            final List<String> names = new ArrayList<>();
            this.network().groups().forEach(group -> names.add(group.name()));
            this.core.proxy().getAllServers().forEach(server -> {
                final String name = server.getServerInfo().getName();
                if (!names.contains(name)) {
                    names.add(name);
                }
            });
            names.stream().filter(name -> name.toLowerCase(Locale.ROOT).startsWith(typed)).forEach(builder::suggest);
            return builder.buildFuture();
        };
    }

    // ---- /network servers --------------------------------------------------------------------

    private void listServers(final CommandSource source) {
        final Texts texts = this.texts();
        final Locale locale = texts.locale(source);
        final NetworkImpl network = this.network();
        texts.send(source, Msg.of("onetwork.servers.header"));
        for (final GroupInfo group : network.groups()) {
            final GroupSnapshot state = network.groupState(group.name());
            texts.send(source, Msg.of("onetwork.servers.group",
                Argument.string("group", group.name()),
                Argument.string("display", group.displayName()),
                Argument.string("role", group.role().name().toLowerCase(Locale.ROOT)),
                Argument.string("versions", group.versions().text()),
                Argument.component("state", ServerStates.of(state, texts.format(), locale))));
            for (final ServerSnapshot server : state.servers()) {
                texts.send(source, Msg.of("onetwork.servers.server",
                    Argument.string("server", server.server()),
                    Argument.component("state", ServerStates.of(server, texts.format(), locale)),
                    Argument.string("source", server.source()),
                    Argument.string("version", server.version() == null ? "?" : server.version())));
                for (final String warning : network.stateStore().warnings(server.server())) {
                    texts.send(source, Msg.of("onetwork.servers.warning", Argument.string("warning", warning)));
                }
            }
        }
    }

    // ---- /network send -----------------------------------------------------------------------

    private boolean knownTarget(final CommandSource source, final String target) {
        if (this.network().resolve(target).isEmpty()) {
            this.texts().send(source, Msg.of("onetwork.send.unknown-target", Argument.string("target", target)));
            return false;
        }
        return true;
    }

    private void sendPlayer(final CommandSource source, final String name, final String target) {
        final Optional<Player> player = this.core.proxy().getPlayer(name);
        if (player.isEmpty()) {
            this.texts().send(source, Msg.of("onetwork.common.player-not-found", Argument.string("player", name)));
            return;
        }
        if (!this.knownTarget(source, target)) {
            return;
        }
        this.start(source, List.of(player.get().getUniqueId()), target, player.get().getUsername());
    }

    private void sendFrom(final CommandSource source, final String kind, final String from, final String target) {
        if (!this.knownTarget(source, target)) {
            return;
        }
        final List<UUID> players = new ArrayList<>();
        switch (kind) {
            case "all" -> this.core.proxy().getAllPlayers().forEach(player -> players.add(player.getUniqueId()));
            case "server" -> {
                final Optional<RegisteredServer> server = this.core.proxy().getServer(from);
                if (server.isEmpty()) {
                    this.texts().send(source, Msg.of("onetwork.send.unknown-target", Argument.string("target", from)));
                    return;
                }
                server.get().getPlayersConnected().forEach(player -> players.add(player.getUniqueId()));
            }
            default -> {
                final Optional<GroupInfo> group = this.network().group(from);
                if (group.isEmpty()) {
                    this.texts().send(source, Msg.of("onetwork.send.unknown-target", Argument.string("target", from)));
                    return;
                }
                for (final String server : group.get().servers()) {
                    this.core.proxy().getServer(server).ifPresent(registered ->
                        registered.getPlayersConnected().forEach(player -> players.add(player.getUniqueId())));
                }
            }
        }
        if (players.isEmpty()) {
            this.texts().send(source, Msg.of("onetwork.send.nobody"));
            return;
        }
        this.start(source, players, target, kind.equals("all") ? "all" : from);
    }

    private void start(final CommandSource source, final List<UUID> players, final String target, final String what) {
        final TransferHandle handle = this.core.transfers().move(new TransferRequest(players, target, TransferCause.SEND, List.of(), null));
        final String actor = source instanceof final Player staff ? staff.getUsername() : "Console";
        this.core.logger().info("{} sends {} ({} players) to {} (transfer #{}).", actor, what, players.size(), target, handle.id());
        final Component cancel = Component.translatable("onetwork.send.cancel-button")
            .clickEvent(ClickEvent.suggestCommand("/network send cancel " + handle.id()));
        this.texts().send(source, Msg.of("onetwork.send.started", Argument.numeric("id", handle.id()),
            Argument.numeric("count", players.size()), Argument.string("target", this.network().displayName(target)),
            Argument.component("cancel", cancel)));
        handle.completion().thenAccept(progress -> this.texts().send(source, this.progressLine("onetwork.send.finished", handle, progress)));
    }

    private Component progressLine(final String key, final TransferHandle handle, final TransferProgress progress) {
        return Msg.of(key, Argument.numeric("id", handle.id()), Argument.string("target", handle.target()),
            Argument.numeric("moved", progress.moved()), Argument.numeric("failed", progress.failed()),
            Argument.numeric("skipped", progress.skipped()), Argument.numeric("remaining", progress.remaining()),
            Argument.numeric("total", progress.total()),
            Argument.component("note", progress.note() == null ? Component.empty() : Msg.of("onetwork.send.note", Argument.string("note", progress.note()))),
            Argument.component("cancelled", progress.cancelled() ? Msg.of("onetwork.send.cancelled-mark") : Component.empty()));
    }

    private void transfers(final CommandSource source) {
        final List<TransferHandle> active = this.core.transfers().active();
        if (active.isEmpty()) {
            this.texts().send(source, Msg.of("onetwork.send.none-running"));
            return;
        }
        this.texts().send(source, Msg.of("onetwork.send.status-header"));
        for (final TransferHandle handle : active) {
            this.texts().send(source, this.progressLine("onetwork.send.status-line", handle, handle.progress()));
        }
    }

    private void cancel(final CommandSource source, final int id) {
        final Optional<TransferHandle> handle = this.core.transfers().handle(id);
        if (handle.isEmpty() || handle.get().progress().done()) {
            this.texts().send(source, Msg.of("onetwork.send.not-running", Argument.numeric("id", id)));
            return;
        }
        handle.get().cancel();
        this.core.logger().info("{} cancelled transfer #{}.", source instanceof final Player staff ? staff.getUsername() : "Console", id);
        this.texts().send(source, this.progressLine("onetwork.send.cancelled", handle.get(), handle.get().progress()));
    }

    // ---- /network start | restart | stop -----------------------------------------------------

    private static String actor(final CommandSource source) {
        return source instanceof final Player staff ? staff.getUsername() : "Console";
    }

    private void start(final CommandSource source, final String target) {
        final List<String> servers = this.network().resolve(target);
        if (servers.isEmpty()) {
            this.texts().send(source, Msg.of("onetwork.send.unknown-target", Argument.string("target", target)));
            return;
        }
        final PelicanClient pelican = this.core.pelican();
        for (final String server : servers) {
            if (pelican == null || !pelican.canPower(server)) {
                this.texts().send(source, Msg.of("onetwork.power.not-mapped", Argument.string("server", server)));
                continue;
            }
            this.core.logger().info("{} starts {} through Pelican.", actor(source), server);
            this.core.bridgeService().powerSent(server, actor(source));
            this.texts().send(source, Msg.of("onetwork.power.starting", Argument.string("server", server)));
            pelican.power(server, PelicanClient.Signal.START).thenAccept(result -> this.texts().send(source, result.ok()
                ? Msg.of("onetwork.power.start-ok", Argument.string("server", server))
                : Msg.of("onetwork.power.failed", Argument.string("server", server), Argument.string("reason", result.detail()))));
        }
    }

    private void countdown(final CommandSource source, final BridgeMessage.Action action, final String target, final String time,
                           final @Nullable String reason) {
        final List<String> servers = this.network().resolve(target);
        if (servers.isEmpty()) {
            this.texts().send(source, Msg.of("onetwork.send.unknown-target", Argument.string("target", target)));
            return;
        }
        final java.time.Duration duration = de.drhadrian.oNetwork.config.YamlValues.parseDuration(time);
        if (duration == null || duration.toSeconds() < 1 || duration.toSeconds() > BridgeCodec.MAX_SECONDS) {
            this.texts().send(source, Msg.of("onetwork.power.bad-time", Argument.string("time", time)));
            return;
        }
        final String cleaned = reason == null ? null : reason.strip();
        if (cleaned != null && !BridgeCodec.validReason(cleaned)) {
            this.texts().send(source, Msg.of("onetwork.restart.bad-reason"));
            return;
        }
        final BridgeService.Reporter reporter = report -> this.tell(source, action, report);
        for (final BridgeService.Report report : this.core.bridgeService().requestCountdown(servers, action, (int) duration.toSeconds(), cleaned,
            actor(source), reporter)) {
            this.tell(source, action, report);
        }
    }

    private void cancelCountdown(final CommandSource source, final BridgeMessage.Action action, final String target) {
        final List<String> servers = this.network().resolve(target);
        if (servers.isEmpty()) {
            this.texts().send(source, Msg.of("onetwork.send.unknown-target", Argument.string("target", target)));
            return;
        }
        final BridgeService.Reporter reporter = report -> this.tell(source, action, report);
        for (final BridgeService.Report report : this.core.bridgeService().requestCancel(servers, action, actor(source), reporter)) {
            this.tell(source, action, report);
        }
    }

    /** One line for one server's report, in the sender's language. */
    private void tell(final CommandSource source, final BridgeMessage.Action action, final BridgeService.Report report) {
        final String server = report.server();
        final String detail = report.detail() == null ? "" : report.detail();
        this.texts().send(source, Msg.of("onetwork.power." + report.kind().name().toLowerCase(Locale.ROOT).replace('_', '-'),
            Argument.string("server", server), Argument.string("display", this.network().displayName(server)),
            Argument.component("action", Msg.of("onetwork.power.action." + action.wire())),
            Argument.string("detail", detail), Argument.string("variable", BridgeSigner.SECRET_VARIABLE)));
    }
}
