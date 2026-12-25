package de.drhadrian.oNetwork.module.fallback;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.velocitypowered.api.command.BrigadierCommand;
import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.event.connection.DisconnectEvent;
import com.velocitypowered.api.event.player.KickedFromServerEvent;
import com.velocitypowered.api.event.player.ServerPostConnectEvent;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ServerConnection;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import de.drhadrian.oNetwork.api.health.HealthCheck;
import de.drhadrian.oNetwork.api.module.Module;
import de.drhadrian.oNetwork.api.module.ModuleContext;
import de.drhadrian.oNetwork.api.module.ModuleInfo;
import de.drhadrian.oNetwork.api.server.Reachability;
import de.drhadrian.oNetwork.api.server.ServerStatus;
import de.drhadrian.oNetwork.api.service.FallbackService;
import de.drhadrian.oNetwork.api.text.Msg;
import de.drhadrian.oNetwork.api.text.Palette;
import de.drhadrian.oNetwork.api.text.ServerStates;
import de.drhadrian.oNetwork.api.text.Texts;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.JoinConfiguration;
import net.kyori.adventure.text.minimessage.translation.Argument;
import net.kyori.adventure.title.Title;
import org.jspecify.annotations.Nullable;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Module {@code fallback}: when a backend stops, restarts or crashes, its players are moved to a
 * fallback server (the lobby) instead of seeing a disconnect screen. Real kicks (bans, anticheat,
 * staff) are never redirected. It changes the result of Velocity's {@link KickedFromServerEvent},
 * the same event Velocity uses for its own failover.
 */
public final class FallbackModule implements Module {

    public static final String ID = "fallback";

    private static final ModuleInfo INFO = new ModuleInfo(ID, "Fallback",
        "Moves players to a fallback server when their server stops or crashes.", "1.0.0", List.of());
    /** At most this many moved players are listed by the status command. */
    private static final int LIST_LIMIT = 10;

    /** What the handlers and commands read; null while the module is off. */
    private record Running(ModuleContext context, FallbackSettings settings, KickClassifier classifier, FallbackTracker tracker) {
    }

    private final Clock clock;
    private volatile @Nullable Running running;

    public FallbackModule() {
        this(Clock.systemUTC());
    }

    FallbackModule(final Clock clock) {
        this.clock = clock;
    }

    @Override
    public ModuleInfo info() {
        return INFO;
    }

    @Override
    public Set<String> freeFormConfigSections() {
        return Set.of("chains", "display-names");
    }

    @Override
    public void enable(final ModuleContext context) {
        final FallbackSettings settings = FallbackSettings.read(context.config());
        for (final String server : settings.servers()) {
            if (!context.servers().registered(server)) {
                context.logger().warn("Server {} from the fallback config isn't in velocity.toml [servers].", server);
            }
        }
        final FallbackTracker tracker = new FallbackTracker(this.clock);
        for (final Player player : context.proxy().getAllPlayers()) {
            if (player.getCurrentServer().isPresent()) {
                tracker.seedConnected(player.getUniqueId());
            }
        }
        context.servers().watch(settings.fallbackServers());
        context.services().provide(FallbackService.class, tracker);
        this.running = new Running(context, settings, KickClassifier.of(settings), tracker);
        context.listen(KickedFromServerEvent.class, (short) 0, this::kicked);
        context.listen(ServerPostConnectEvent.class, (short) 0, this::connected);
        context.listen(DisconnectEvent.class, (short) 0, event -> {
            final Running current = this.running;
            if (current != null) {
                current.tracker().left(event.getPlayer().getUniqueId());
            }
        });
        context.command(this.command());
    }

    @Override
    public void disable(final ModuleContext context) {
        this.running = null;
    }

    // ---- events -------------------------------------------------------------------------------

    /** Decides a kick from cached state only; never waits (Velocity waits for this event). */
    private void kicked(final KickedFromServerEvent event) {
        final Running current = this.running;
        if (current == null) {
            return;
        }
        final Player player = event.getPlayer();
        final UUID id = player.getUniqueId();
        final String server = event.getServer().getServerInfo().getName();
        final Optional<FallbackTracker.Pending> pending = current.tracker().pending(id);
        final String connectedTo = player.getCurrentServer().map(connection -> connection.getServerInfo().getName()).orElse(null);
        final ServerStatus servers = current.context().servers();
        final KickPolicy.Decision decision = KickPolicy.decide(current.settings(), current.classifier(),
            new KickPolicy.Kick(server, connectedTo, event.getServerKickReason(), pending, current.tracker().hasConnected(id)),
            servers::of, servers::registered, current.tracker().now());
        switch (decision) {
            case KickPolicy.Untouched _ -> {
                // Velocity keeps the player where they are and tells them why.
            }
            case KickPolicy.PassThrough _ -> {
                current.tracker().clearPending(id);
                event.setResult(KickedFromServerEvent.DisconnectPlayer.create(
                    event.getServerKickReason().orElse(event.getPlayerFriendlyKickMessage())));
            }
            case KickPolicy.Redirect redirect -> {
                if (pending.isEmpty()) {
                    current.tracker().countKick();
                }
                final Optional<RegisteredServer> target = current.context().proxy().getServer(redirect.pending().to());
                if (target.isEmpty()) {
                    current.tracker().clearPending(id);
                    event.setResult(this.noFallback(current, player, redirect.pending().from()));
                    return;
                }
                current.tracker().startPending(id, redirect.pending());
                event.setResult(KickedFromServerEvent.RedirectPlayer.create(target.get()));
                current.context().logger().info("Moving {} from {} to {} ({}).", player.getUsername(), redirect.pending().from(),
                    redirect.pending().to(), redirect.pending().cause().name().toLowerCase(Locale.ROOT));
            }
            case KickPolicy.Disconnect disconnect -> {
                if (pending.isEmpty()) {
                    current.tracker().countKick();
                }
                current.tracker().clearPending(id);
                event.setResult(this.noFallback(current, player, disconnect.from()));
                current.context().logger().info("Disconnecting {}: {} is unavailable and no fallback server is up.", player.getUsername(), disconnect.from());
            }
        }
    }

    private KickedFromServerEvent.ServerKickResult noFallback(final Running current, final Player player, final String from) {
        final Texts texts = current.context().texts();
        final Component screen = Msg.of("onetwork.fallback.disconnect",
            Argument.string("network", texts.prefixName()),
            Argument.string("server", current.settings().displayName(from)));
        return KickedFromServerEvent.DisconnectPlayer.create(texts.render(screen, texts.locale(player)));
    }

    /** A connection finished: completes a move (and tells the player) or ends an earlier one. */
    private void connected(final ServerPostConnectEvent event) {
        final Running current = this.running;
        if (current == null) {
            return;
        }
        final Player player = event.getPlayer();
        final String server = player.getCurrentServer().map(ServerConnection::getServerInfo).map(info -> info.getName()).orElse(null);
        current.tracker().connectedTo(player.getUniqueId(), player.getUsername(), server)
            .ifPresent(arrival -> this.tell(current, player, arrival));
    }

    /** The chat message and (if on) the title for a finished move, in the player's language. */
    private void tell(final Running current, final Player player, final FallbackTracker.Arrival arrival) {
        final FallbackService.Move move = arrival.move();
        final String kind = arrival.initial() ? "unavailable" : move.cause() == FallbackService.Cause.CRASH ? "crash" : "restart";
        final Component server = Component.text(current.settings().displayName(move.from()));
        final Component target = Component.text(current.settings().displayName(move.to()));
        final Texts texts = current.context().texts();
        texts.send(player, Msg.of("onetwork.fallback.moved-" + kind,
            Argument.component("server", server), Argument.component("target", target)));
        final FallbackSettings.TitleSettings title = current.settings().title();
        if (title.enabled()) {
            final Locale locale = texts.locale(player);
            player.showTitle(Title.title(
                texts.render(Component.translatable("onetwork.fallback.title-" + kind, Argument.component("server", server)).color(Palette.PRIMARY), locale),
                texts.render(Msg.of("onetwork.fallback.subtitle", Argument.component("target", target)), locale),
                Title.Times.times(title.fadeIn(), title.stay(), title.fadeOut())));
        }
    }

    // ---- commands -----------------------------------------------------------------------------

    private LiteralArgumentBuilder<CommandSource> command() {
        return BrigadierCommand.literalArgumentBuilder(ID)
            .requires(source -> Permissions.ALL.stream().anyMatch(source::hasPermission))
            .then(BrigadierCommand.literalArgumentBuilder("status")
                .requires(source -> source.hasPermission(Permissions.STATUS))
                .executes(ctx -> {
                    this.status(ctx.getSource());
                    return Command.SINGLE_SUCCESS;
                }))
            .then(BrigadierCommand.literalArgumentBuilder("test")
                .requires(source -> source.hasPermission(Permissions.TEST))
                .then(BrigadierCommand.requiredArgumentBuilder("player", StringArgumentType.word())
                    .suggests((ctx, builder) -> {
                        final Running current = this.running;
                        if (current != null) {
                            final String typed = builder.getRemainingLowerCase();
                            for (final Player player : current.context().proxy().getAllPlayers()) {
                                if (player.getUsername().toLowerCase(Locale.ROOT).startsWith(typed)) {
                                    builder.suggest(player.getUsername());
                                }
                            }
                        }
                        return builder.buildFuture();
                    })
                    .executes(ctx -> {
                        this.test(ctx.getSource(), StringArgumentType.getString(ctx, "player"));
                        return Command.SINGLE_SUCCESS;
                    })));
    }

    private void status(final CommandSource source) {
        final Running current = this.running;
        if (current == null) {
            return;
        }
        final Texts texts = current.context().texts();
        try {
            final Locale locale = texts.locale(source);
            texts.send(source, Msg.of("onetwork.fallback.status-header"));
            for (final String server : current.settings().chains().keySet()) {
                texts.send(source, Msg.of("onetwork.fallback.status-chain", Argument.string("server", server),
                    Argument.component("chain", this.chain(current, current.settings().chainFor(server), locale))));
            }
            texts.send(source, Msg.of("onetwork.fallback.status-default-chain",
                Argument.component("chain", this.chain(current, current.settings().defaultChain(), locale))));
            final List<FallbackService.Move> moved = current.tracker().movedAway();
            texts.send(source, Msg.of("onetwork.fallback.status-moved", Argument.component("count", texts.format().integer(moved.size(), locale))));
            for (final FallbackService.Move move : moved.subList(0, Math.min(LIST_LIMIT, moved.size()))) {
                texts.send(source, Msg.of("onetwork.fallback.status-moved-line",
                    Argument.string("player", move.playerName()),
                    Argument.string("from", move.from()),
                    Argument.string("to", move.to()),
                    Argument.component("cause", Msg.of("onetwork.fallback.cause." + move.cause().name().toLowerCase(Locale.ROOT))),
                    Argument.component("ago", texts.format().duration(Duration.between(move.at(), this.clock.instant()), locale))));
            }
            if (moved.size() > LIST_LIMIT) {
                texts.send(source, Msg.of("onetwork.fallback.status-moved-more",
                    Argument.component("count", texts.format().integer(moved.size() - LIST_LIMIT, locale))));
            }
            texts.send(source, Msg.of("onetwork.fallback.status-kicks",
                Argument.component("count", texts.format().integer(current.tracker().kicksHandled(), locale))));
        } catch (final RuntimeException e) {
            current.context().logger().error("/network fallback status failed", e);
            texts.send(source, Msg.of("onetwork.common.internal-error"));
        }
    }

    private Component chain(final Running current, final List<String> servers, final Locale locale) {
        if (servers.isEmpty()) {
            return Msg.of("onetwork.fallback.chain-empty");
        }
        final List<Component> parts = new ArrayList<>();
        for (final String server : servers) {
            parts.add(Msg.of("onetwork.fallback.chain-server", Argument.string("server", server),
                Argument.component("state", ServerStates.of(current.context().servers().of(server), current.context().texts().format(), locale))));
        }
        return Component.join(JoinConfiguration.separator(Component.text(" → ", Palette.SEPARATOR)), parts);
    }

    /** {@code /network fallback test <player>}: moves the player as if their server restarted; never disconnects them. */
    private void test(final CommandSource source, final String name) {
        final Running current = this.running;
        if (current == null) {
            return;
        }
        final Texts texts = current.context().texts();
        try {
            final Optional<Player> found = current.context().proxy().getPlayer(name);
            if (found.isEmpty()) {
                texts.send(source, Msg.of("onetwork.common.player-not-found", Argument.string("player", name)));
                return;
            }
            final Player player = found.get();
            final Optional<ServerConnection> on = player.getCurrentServer();
            if (on.isEmpty()) {
                texts.send(source, Msg.of("onetwork.fallback.test-no-server", Argument.string("player", player.getUsername())));
                return;
            }
            final String from = on.get().getServerInfo().getName();
            final ServerStatus servers = current.context().servers();
            final Optional<String> next = FallbackRouter.next(current.settings().chainFor(from), Set.of(from), servers::of, servers::registered);
            final Optional<RegisteredServer> target = next.flatMap(server -> current.context().proxy().getServer(server));
            if (target.isEmpty()) {
                texts.send(source, Msg.of("onetwork.fallback.test-no-fallback",
                    Argument.string("player", player.getUsername()), Argument.string("server", from)));
                return;
            }
            final String to = next.get();
            final Set<String> tried = new LinkedHashSet<>(List.of(from, to));
            current.tracker().startPending(player.getUniqueId(),
                new FallbackTracker.Pending(from, to, FallbackService.Cause.TEST, false, tried, current.tracker().now()));
            texts.send(source, Msg.of("onetwork.fallback.test-moving",
                Argument.string("player", player.getUsername()), Argument.string("server", from), Argument.string("target", to)));
            current.context().logger().info("{} runs a fallback test for {} ({} -> {}).", source instanceof final Player staff ? staff.getUsername() : "Console",
                player.getUsername(), from, to);
            player.createConnectionRequest(target.get()).connect().whenComplete((result, error) -> {
                if (error != null || result == null || !result.isSuccessful()) {
                    current.tracker().clearPending(player.getUniqueId());
                    final Component reason = error != null ? Component.text(String.valueOf(error.getMessage()))
                        : result == null ? Component.empty()
                        : result.getReasonComponent().orElse(Component.text(result.getStatus().name().toLowerCase(Locale.ROOT).replace('_', ' ')));
                    texts.send(source, Msg.of("onetwork.fallback.test-failed", Argument.string("player", player.getUsername()),
                        Argument.string("target", to), Argument.component("reason", reason)));
                } else {
                    texts.send(source, Msg.of("onetwork.fallback.test-done",
                        Argument.string("player", player.getUsername()), Argument.string("target", to)));
                }
            });
        } catch (final RuntimeException e) {
            current.context().logger().error("/network fallback test {} failed", name, e);
            texts.send(source, Msg.of("onetwork.common.internal-error"));
        }
    }

    // ---- health -------------------------------------------------------------------------------

    @Override
    public List<HealthCheck> healthChecks() {
        return List.of(new ServersCheck(), new FallbacksCheck(), new KicksCheck());
    }

    /** Every server of the chains exists in velocity.toml. */
    private final class ServersCheck implements HealthCheck {
        @Override
        public String id() {
            return "servers";
        }

        @Override
        public Result run() {
            final Running current = FallbackModule.this.running;
            if (current == null) {
                return Result.ok(Component.translatable("onetwork.status.value.none"));
            }
            final Set<String> servers = current.settings().servers();
            final List<String> missing = servers.stream().filter(server -> !current.context().servers().registered(server)).toList();
            final Component value = Component.text(String.join(", ", servers));
            return missing.isEmpty() ? Result.ok(value)
                : Result.warn(value, Component.translatable("onetwork.status.reason.unregistered", Argument.string("servers", String.join(", ", missing))));
        }
    }

    /** Every fallback server answered the last ping. */
    private final class FallbacksCheck implements HealthCheck {
        @Override
        public String id() {
            return "fallbacks";
        }

        @Override
        public Result run() {
            final Running current = FallbackModule.this.running;
            if (current == null) {
                return Result.ok(Component.translatable("onetwork.status.value.none"));
            }
            final List<String> down = new ArrayList<>();
            final List<String> all = new ArrayList<>(current.settings().fallbackServers());
            for (final String server : all) {
                if (current.context().servers().of(server).state() == Reachability.State.DOWN) {
                    down.add(server);
                }
            }
            final Component value = Component.text(String.join(", ", all));
            if (all.isEmpty()) {
                return Result.warn(Component.translatable("onetwork.status.value.none"), Component.translatable("onetwork.fallback.reason.no-fallbacks"));
            }
            return down.isEmpty() ? Result.ok(value)
                : Result.warn(value, Component.translatable("onetwork.fallback.reason.down", Argument.string("servers", String.join(", ", down))));
        }
    }

    /** How many kicks were handled since the module started (and how many players are away). */
    private final class KicksCheck implements HealthCheck {
        @Override
        public String id() {
            return "kicks";
        }

        @Override
        public Result run() {
            final Running current = FallbackModule.this.running;
            if (current == null) {
                return Result.ok(Component.translatable("onetwork.status.value.none"));
            }
            return Result.ok(Component.translatable("onetwork.fallback.value.kicks",
                Argument.numeric("kicks", current.tracker().kicksHandled()),
                Argument.numeric("away", current.tracker().movedAway().size())));
        }
    }
}
