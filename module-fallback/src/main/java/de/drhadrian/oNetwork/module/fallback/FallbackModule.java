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
import de.drhadrian.oNetwork.api.network.GroupInfo;
import de.drhadrian.oNetwork.api.network.KickEvent;
import de.drhadrian.oNetwork.api.network.Network;
import de.drhadrian.oNetwork.api.network.PlayerCause;
import de.drhadrian.oNetwork.api.network.ServerSnapshot;
import de.drhadrian.oNetwork.api.network.ServerState;
import de.drhadrian.oNetwork.api.network.StateChange;
import de.drhadrian.oNetwork.api.service.FallbackService;
import de.drhadrian.oNetwork.api.text.Msg;
import de.drhadrian.oNetwork.api.text.Palette;
import de.drhadrian.oNetwork.api.text.ServerStates;
import de.drhadrian.oNetwork.api.text.Texts;
import de.drhadrian.oNetwork.api.transfer.GateDecision;
import de.drhadrian.oNetwork.api.transfer.TransferCause;
import de.drhadrian.oNetwork.api.transfer.TransferHandle;
import de.drhadrian.oNetwork.api.transfer.TransferRequest;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.JoinConfiguration;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.minimessage.translation.Argument;
import net.kyori.adventure.title.Title;
import org.jspecify.annotations.Nullable;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Module {@code fallback}: when a backend stops, restarts or crashes, its players are moved to a
 * fallback server (the lobby) instead of seeing a disconnect screen. Real kicks (bans, anticheat,
 * staff) are never redirected. It changes the result of Velocity's {@link KickedFromServerEvent},
 * the same event Velocity uses for its own failover; the kick texts stay the last safety net when no
 * bridge announces anything.
 *
 * <p>With a bridge countdown the players are moved early, in waves, before the server goes down; when
 * the server is back they are offered a way back ({@code /network fallback return}, a click in chat).
 */
public final class FallbackModule implements Module {

    public static final String ID = "fallback";

    private static final ModuleInfo INFO = new ModuleInfo(ID, "Fallback",
        "Moves players to a fallback server when their server stops or crashes.", "1.1.0", List.of());
    /** At most this many moved players are listed by the status command. */
    private static final int LIST_LIMIT = 10;
    /** The early move starts at least this long before the countdown ends plus the time the waves need. */
    static final Duration WAVE_MARGIN = Duration.ofSeconds(5);
    /** The action bar is refreshed this often. */
    private static final int ACTION_BAR_EVERY = 2;

    /** An early move of one countdown. */
    private record EarlyMove(Instant eta, TransferHandle handle) {
    }

    /** What the handlers and commands read; null while the module is off. */
    private record Running(ModuleContext context, FallbackSettings settings, KickClassifier classifier, FallbackTracker tracker,
                           Map<String, EarlyMove> early) {
    }

    private final Clock clock;
    private volatile @Nullable Running running;
    private int ticks;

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
        return Set.of("chains");
    }

    @Override
    public void enable(final ModuleContext context) {
        final FallbackSettings settings = FallbackSettings.read(context.config());
        for (final String name : settings.servers()) {
            if (context.network().resolve(name).isEmpty()) {
                context.config().problem("chains", name, "is neither a group nor a server in velocity.toml", "skipped in the chains");
            }
        }
        final FallbackTracker tracker = new FallbackTracker(this.clock);
        for (final Player player : context.proxy().getAllPlayers()) {
            if (player.getCurrentServer().isPresent()) {
                tracker.seedConnected(player.getUniqueId());
            }
        }
        context.services().provide(FallbackService.class, tracker);
        final Running started = new Running(context, settings, KickClassifier.of(settings), tracker, new ConcurrentHashMap<>());
        this.running = started;
        context.listen(KickedFromServerEvent.class, (short) 0, this::kicked);
        context.listen(ServerPostConnectEvent.class, (short) 0, this::connected);
        context.listen(DisconnectEvent.class, (short) 0, event -> {
            final Running current = this.running;
            if (current != null) {
                current.tracker().left(event.getPlayer().getUniqueId());
            }
        });
        context.network().onStateChange(change -> this.stateChanged(started, change));
        context.repeat(Duration.ofSeconds(1), Duration.ofSeconds(1), () -> this.tick(started));
        context.command(this.command());
    }

    @Override
    public void disable(final ModuleContext context) {
        // The context cancels the early moves, the listeners and the task.
        this.running = null;
    }

    /** The router's view for one player (null: any version, no gates, for status and early-move targets). */
    private static FallbackRouter.Probe probe(final ModuleContext context, final @Nullable Player player) {
        final Network network = context.network();
        return new FallbackRouter.Probe() {
            @Override
            public List<String> servers(final String entry) {
                return network.resolve(entry);
            }

            @Override
            public ServerSnapshot state(final String server) {
                return network.state(server);
            }

            @Override
            public boolean accepts(final String server) {
                return player == null || network.accepts(server, player.getProtocolVersion().getProtocol());
            }

            @Override
            public boolean allowed(final String server) {
                return player == null || !(context.transfers().check(player, server, TransferCause.FALLBACK) instanceof GateDecision.Deny);
            }
        };
    }

    private static List<String> chainFor(final Running current, final String server) {
        final String group = current.context().network().groupOf(server).map(GroupInfo::name).orElse(null);
        return current.settings().chainFor(server, group);
    }

    // ---- kicks ----------------------------------------------------------------------------------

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
        final Network network = current.context().network();
        final boolean wasOn = server.equals(connectedTo) && pending.isEmpty();
        final ServerSnapshot before = network.state(server);
        final boolean announcedStop = before.state() == ServerState.STOPPING && before.eta() != null;
        // Tell the state rules first (a crash or restart kick is an incident), then ask what players are told.
        if (wasOn) {
            final KickClassifier.Kind kind = current.classifier().classify(event.getServerKickReason());
            network.reportKick(new KickEvent(id, server, switch (kind) {
                case RESTART -> KickEvent.Kind.RESTART;
                case CRASH -> KickEvent.Kind.CRASH;
                case OTHER -> KickEvent.Kind.REAL;
            }, this.clock.instant()));
        }
        final PlayerCause told = network.state(server).playerCause();
        final FallbackService.Cause stateCause = !wasOn ? null
            : told == PlayerCause.RESTART ? FallbackService.Cause.RESTART
            : announcedStop || told == PlayerCause.STOP && network.state(server).eta() != null ? FallbackService.Cause.STOP : null;
        final KickPolicy.Decision decision = KickPolicy.decide(name -> chainFor(current, name), current.classifier(),
            new KickPolicy.Kick(server, connectedTo, event.getServerKickReason(), pending, current.tracker().hasConnected(id)),
            new ChainProbe(current, player), stateCause, current.tracker().now());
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
                // The kick path moves this player itself: no transfer may move or count them again.
                current.context().transfers().withdraw(id);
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
                current.context().transfers().withdraw(id);
                if (pending.isEmpty()) {
                    current.tracker().countKick();
                }
                current.tracker().clearPending(id);
                event.setResult(this.noFallback(current, player, disconnect.from()));
                current.context().logger().info("Disconnecting {}: {} is unavailable and no fallback server is up.", player.getUsername(), disconnect.from());
            }
        }
    }

    /** The chain's servers as the router sees them for one player, excluding servers in the kicked server's group. */
    private record ChainProbe(Running current, Player player) implements FallbackRouter.Probe {
        @Override
        public List<String> servers(final String entry) {
            return this.current.context().network().resolve(entry);
        }

        @Override
        public ServerSnapshot state(final String server) {
            return this.current.context().network().state(server);
        }

        @Override
        public boolean accepts(final String server) {
            return this.current.context().network().accepts(server, this.player.getProtocolVersion().getProtocol());
        }

        @Override
        public boolean allowed(final String server) {
            return !(this.current.context().transfers().check(this.player, server, TransferCause.FALLBACK) instanceof GateDecision.Deny);
        }
    }

    private KickedFromServerEvent.ServerKickResult noFallback(final Running current, final Player player, final String from) {
        final Texts texts = current.context().texts();
        final Component screen = Msg.of("onetwork.fallback.disconnect",
            Argument.string("network", texts.prefixName()),
            Argument.string("server", current.context().network().displayName(from)));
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
        final String kind = arrival.initial() ? "unavailable" : switch (move.cause()) {
            case CRASH -> "crash";
            case STOP -> "stop";
            case RESTART, TEST -> "restart";
        };
        final Network network = current.context().network();
        final Component server = Component.text(network.displayName(move.from()));
        final Component target = Component.text(network.displayName(move.to()));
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

    // ---- early moves, return, action bar ---------------------------------------------------------

    /** Every second: starts early moves when a countdown gets close; refreshes the action bar. */
    private void tick(final Running current) {
        if (this.running != current) {
            return;
        }
        if (current.settings().earlyMove() != null) {
            for (final ServerSnapshot snapshot : current.context().network().states()) {
                this.maybeMoveEarly(current, snapshot);
            }
        }
        if (current.settings().actionBar() && ++this.ticks % ACTION_BAR_EVERY == 0) {
            this.actionBars(current);
        }
    }

    /**
     * When to start moving the players of an announced restart: {@code lead} before its end, or earlier when
     * the waves need longer ({@code players ÷ rate + 5 s}).
     */
    static Instant earlyStart(final Instant eta, final Duration lead, final int players, final int rate) {
        final Duration waves = Duration.ofSeconds((players + Math.max(1, rate) - 1) / Math.max(1, rate)).plus(WAVE_MARGIN);
        return eta.minus(waves.compareTo(lead) > 0 ? waves : lead);
    }

    private void maybeMoveEarly(final Running current, final ServerSnapshot snapshot) {
        final Duration lead = current.settings().earlyMove();
        if (lead == null || snapshot.state() != ServerState.RESTARTING && snapshot.state() != ServerState.STOPPING || snapshot.eta() == null) {
            return;
        }
        final String server = snapshot.server();
        final EarlyMove running = current.early().get(server);
        if (running != null && running.eta().equals(snapshot.eta())) {
            return;
        }
        final Optional<RegisteredServer> registered = current.context().proxy().getServer(server);
        if (registered.isEmpty()) {
            return;
        }
        final List<UUID> players = registered.get().getPlayersConnected().stream().map(Player::getUniqueId).toList();
        if (players.isEmpty()) {
            return;
        }
        final Instant start = earlyStart(snapshot.eta(), lead, players.size(), current.context().transfers().playersPerSecond());
        if (this.clock.instant().isBefore(start)) {
            return;
        }
        final Set<String> own = new LinkedHashSet<>(current.context().network().groupOf(server).map(GroupInfo::servers).orElse(List.of(server)));
        final Optional<List<String>> chain = FallbackRouter.firstUsable(chainFor(current, server), own, probe(current.context(), null));
        if (chain.isEmpty()) {
            current.early().put(server, new EarlyMove(snapshot.eta(), new FinishedHandle()));
            current.context().logger().warn("{} restarts soon, but no fallback is online: its players stay until the kick path moves them.", server);
            return;
        }
        if (running != null) {
            running.handle().cancel();
        }
        final String target = chain.get().getFirst();
        final List<String> rest = chain.get().subList(1, chain.get().size());
        final TransferHandle handle = current.context().transfers().move(new TransferRequest(players, target, TransferCause.FALLBACK, rest,
            arrival -> this.earlyArrival(current, server, arrival,
                snapshot.state() == ServerState.STOPPING ? FallbackService.Cause.STOP : FallbackService.Cause.RESTART)));
        current.early().put(server, new EarlyMove(snapshot.eta(), handle));
        current.context().logger().info("{} restarts in {} s: moving its {} players to {} early (transfer #{}).", server,
            Math.max(0, Duration.between(this.clock.instant(), snapshot.eta()).toSeconds()), players.size(), target, handle.id());
    }

    private void earlyArrival(final Running current, final String from, final TransferRequest.Arrival arrival, final FallbackService.Cause cause) {
        final Optional<Player> player = current.context().proxy().getPlayer(arrival.player());
        if (player.isEmpty() || this.running != current) {
            return;
        }
        final FallbackService.Move move = new FallbackService.Move(arrival.player(), player.get().getUsername(), from, arrival.server(),
            cause, this.clock.instant());
        current.tracker().recordMove(move);
        this.tell(current, player.get(), new FallbackTracker.Arrival(move, false));
    }

    private void stateChanged(final Running current, final StateChange change) {
        if (this.running != current) {
            return;
        }
        final ServerSnapshot after = change.after();
        final String server = after.server();
        // A countdown that ended without the server going down (cancelled): stop moving its players.
        final boolean wasCountdown = change.before().eta() != null
            && (change.before().state() == ServerState.RESTARTING || change.before().state() == ServerState.STOPPING);
        if (wasCountdown && after.state() != change.before().state() && after.state() != ServerState.CRASHED) {
            final EarlyMove early = current.early().remove(server);
            if (early != null && !early.handle().progress().done() && after.state() == ServerState.ONLINE) {
                early.handle().cancel();
                current.context().logger().info("The restart of {} was cancelled: the early move stopped.", server);
            }
        }
        if (after.state() == ServerState.OFFLINE && "restart timed out".equals(after.note())) {
            current.tracker().dropReturns(server);
            return;
        }
        if (after.state() == ServerState.ONLINE && change.before().state() != ServerState.ONLINE && current.settings().returnOffer() != null) {
            this.offerReturn(current, server, current.settings().returnOffer());
        }
    }

    private void offerReturn(final Running current, final String server, final Duration validFor) {
        final Instant until = this.clock.instant().plus(validFor);
        final Network network = current.context().network();
        final Texts texts = current.context().texts();
        for (final FallbackService.Move move : current.tracker().movedFrom(server)) {
            final Optional<Player> player = current.context().proxy().getPlayer(move.player());
            if (player.isEmpty() || !player.get().hasPermission(Permissions.RETURN)) {
                continue;
            }
            current.tracker().offer(move.player(), until);
            final Component button = Component.translatable("onetwork.fallback.return-button")
                .clickEvent(ClickEvent.runCommand("/network fallback return"))
                .hoverEvent(HoverEvent.showText(Component.translatable("onetwork.fallback.return-hover",
                    Argument.string("server", network.displayName(server)))));
            texts.send(player.get(), Msg.of("onetwork.fallback.return-offer", Argument.string("server", network.displayName(server)),
                Argument.component("button", button), Argument.component("time", texts.format().duration(validFor, texts.locale(player.get())))));
        }
    }

    private void actionBars(final Running current) {
        final Network network = current.context().network();
        final Texts texts = current.context().texts();
        for (final FallbackService.Move move : current.tracker().movedAway()) {
            if (current.tracker().offered(move.player())) {
                continue;
            }
            final ServerSnapshot home = network.state(move.from());
            if (home.state() == ServerState.ONLINE) {
                continue;
            }
            current.context().proxy().getPlayer(move.player()).ifPresent(player -> {
                final Locale locale = texts.locale(player);
                final String key = home.playerCause() == PlayerCause.RESTART || home.state() == ServerState.RESTARTING ? "restarting"
                    : home.state() == ServerState.STARTING ? "starting" : "away";
                final Component line = home.eta() != null && home.eta().isAfter(this.clock.instant())
                    ? Component.translatable("onetwork.fallback.action-bar." + key + "-eta", Argument.string("server", network.displayName(move.from())),
                        Argument.component("time", texts.format().duration(Duration.between(this.clock.instant(), home.eta()), locale)))
                    : Component.translatable("onetwork.fallback.action-bar." + key, Argument.string("server", network.displayName(move.from())));
                player.sendActionBar(texts.render(line, locale));
            });
        }
    }

    /** A placeholder for "no early move possible for this countdown" (so it is only tried once). */
    private static final class FinishedHandle implements TransferHandle {
        @Override
        public int id() {
            return 0;
        }

        @Override
        public TransferCause cause() {
            return TransferCause.FALLBACK;
        }

        @Override
        public String target() {
            return "";
        }

        @Override
        public de.drhadrian.oNetwork.api.transfer.TransferProgress progress() {
            return new de.drhadrian.oNetwork.api.transfer.TransferProgress(0, 0, 0, 0, 0, false, null);
        }

        @Override
        public void cancel() {
        }

        @Override
        public java.util.concurrent.CompletableFuture<de.drhadrian.oNetwork.api.transfer.TransferProgress> completion() {
            return java.util.concurrent.CompletableFuture.completedFuture(this.progress());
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
            .then(BrigadierCommand.literalArgumentBuilder("return")
                .requires(source -> source.hasPermission(Permissions.RETURN))
                .executes(ctx -> {
                    this.returnHome(ctx.getSource());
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

    /** {@code /network fallback return}: back to the server the player was moved away from, if the offer is still valid. */
    private void returnHome(final CommandSource source) {
        final Running current = this.running;
        if (current == null) {
            return;
        }
        final Texts texts = current.context().texts();
        if (!(source instanceof final Player player)) {
            texts.send(source, Msg.of("onetwork.common.player-only"));
            return;
        }
        try {
            final Optional<FallbackService.Move> move = current.tracker().returnable(player.getUniqueId());
            if (move.isEmpty()) {
                texts.send(player, Msg.of("onetwork.fallback.return-none"));
                return;
            }
            final Network network = current.context().network();
            final String target = network.groupOf(move.get().from()).map(GroupInfo::name).orElse(move.get().from());
            if (network.groupState(target).state() != ServerState.ONLINE) {
                texts.send(player, Msg.of("onetwork.fallback.return-not-online", Argument.string("server", network.displayName(target))));
                return;
            }
            texts.send(player, Msg.of("onetwork.fallback.return-moving", Argument.string("server", network.displayName(target))));
            current.context().transfers().move(new TransferRequest(List.of(player.getUniqueId()), target, TransferCause.RETURN, List.of(), null))
                .completion().thenAccept(progress -> {
                    if (progress.moved() == 0 && progress.skipped() == 0) {
                        texts.send(player, Msg.of("onetwork.fallback.return-failed", Argument.string("server", network.displayName(target)),
                            Argument.string("reason", progress.note() == null ? "" : progress.note())));
                    }
                });
        } catch (final RuntimeException e) {
            current.context().logger().error("/network fallback return failed", e);
            texts.send(source, Msg.of("onetwork.common.internal-error"));
        }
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
            for (final Map.Entry<String, List<String>> chain : current.settings().chains().entrySet()) {
                texts.send(source, Msg.of("onetwork.fallback.status-chain", Argument.string("server", chain.getKey()),
                    Argument.component("chain", this.chain(current, chain.getValue(), locale))));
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
            for (final Map.Entry<String, EarlyMove> early : current.early().entrySet()) {
                if (!early.getValue().handle().progress().done()) {
                    texts.send(source, Msg.of("onetwork.fallback.status-early", Argument.string("server", early.getKey()),
                        Argument.numeric("id", early.getValue().handle().id()),
                        Argument.numeric("moved", early.getValue().handle().progress().moved()),
                        Argument.numeric("total", early.getValue().handle().progress().total())));
                }
            }
            texts.send(source, Msg.of("onetwork.fallback.status-kicks",
                Argument.component("count", texts.format().integer(current.tracker().kicksHandled(), locale))));
        } catch (final RuntimeException e) {
            current.context().logger().error("/network fallback status failed", e);
            texts.send(source, Msg.of("onetwork.common.internal-error"));
        }
    }

    private Component chain(final Running current, final List<String> names, final Locale locale) {
        if (names.isEmpty()) {
            return Msg.of("onetwork.fallback.chain-empty");
        }
        final Network network = current.context().network();
        final List<Component> parts = new ArrayList<>();
        for (final String name : names) {
            final Component state = network.group(name).isPresent()
                ? ServerStates.of(network.groupState(name), current.context().texts().format(), locale)
                : ServerStates.of(network.state(name), current.context().texts().format(), locale);
            parts.add(Msg.of("onetwork.fallback.chain-server", Argument.string("server", name), Argument.component("state", state)));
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
            final Optional<String> next = FallbackRouter.next(chainFor(current, from), Set.of(from), new ChainProbe(current, player));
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

    /** Every name of the chains is a group or a server. */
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
            final Set<String> names = current.settings().servers();
            final List<String> missing = names.stream().filter(name -> current.context().network().resolve(name).isEmpty()).toList();
            final Component value = Component.text(String.join(", ", names));
            return missing.isEmpty() ? Result.ok(value)
                : Result.warn(value, Component.translatable("onetwork.status.reason.unregistered", Argument.string("servers", String.join(", ", missing))));
        }
    }

    /** Every fallback has an online server. */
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
            final List<String> all = new ArrayList<>(current.settings().fallbackServers());
            if (all.isEmpty()) {
                return Result.warn(Component.translatable("onetwork.status.value.none"), Component.translatable("onetwork.fallback.reason.no-fallbacks"));
            }
            final List<String> down = new ArrayList<>();
            for (final String name : all) {
                final boolean up = current.context().network().resolve(name).stream()
                    .anyMatch(server -> {
                        final ServerState state = current.context().network().state(server).state();
                        return state == ServerState.ONLINE || state == ServerState.UNKNOWN;
                    });
                if (!up) {
                    down.add(name);
                }
            }
            final Component value = Component.text(String.join(", ", all));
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
