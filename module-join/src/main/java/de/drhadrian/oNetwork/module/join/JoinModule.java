package de.drhadrian.oNetwork.module.join;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.velocitypowered.api.command.BrigadierCommand;
import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.event.player.PlayerChooseInitialServerEvent;
import com.velocitypowered.api.proxy.Player;
import de.drhadrian.oNetwork.api.health.HealthCheck;
import de.drhadrian.oNetwork.api.module.Module;
import de.drhadrian.oNetwork.api.module.ModuleContext;
import de.drhadrian.oNetwork.api.module.ModuleInfo;
import de.drhadrian.oNetwork.api.network.Network;
import de.drhadrian.oNetwork.api.network.ServerSnapshot;
import de.drhadrian.oNetwork.api.network.ServerState;
import de.drhadrian.oNetwork.api.transfer.GateDecision;
import de.drhadrian.oNetwork.api.transfer.TransferCause;
import de.drhadrian.oNetwork.api.text.Msg;
import de.drhadrian.oNetwork.api.text.ServerStates;
import de.drhadrian.oNetwork.api.text.Texts;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.JoinConfiguration;
import net.kyori.adventure.text.minimessage.translation.Argument;
import org.jspecify.annotations.Nullable;

import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Module {@code join}: decides the first server a player is sent to, instead of Velocity's fixed try
 * list. It only changes the choice Velocity already made in {@link PlayerChooseInitialServerEvent};
 * when it finds nothing usable it leaves that choice alone.
 */
public final class JoinModule implements Module {

    public static final String ID = "join";

    private static final ModuleInfo INFO = new ModuleInfo(ID, "Join",
        "Decides where players land when they connect.", "1.1.0", List.of());

    /** What the event handler and commands read; null while the module is off. */
    private record Running(ModuleContext context, JoinSettings settings) {
    }

    private volatile @Nullable Running running;

    @Override
    public ModuleInfo info() {
        return INFO;
    }

    @Override
    public Set<String> freeFormConfigSections() {
        return Set.of("forced-hosts");
    }

    @Override
    public void enable(final ModuleContext context) {
        final JoinSettings settings = JoinSettings.read(context.config());
        for (final String name : settings.names()) {
            if (context.network().resolve(name).isEmpty()) {
                context.config().problem("targets", name, "is neither a group nor a server in velocity.toml", "targets naming it are skipped");
            }
        }
        this.running = new Running(context, settings);
        context.listen(PlayerChooseInitialServerEvent.class, (short) 0, this::choose);
        context.command(this.command());
    }

    @Override
    public void disable(final ModuleContext context) {
        this.running = null;
    }

    /** The login-path handler: reads only cached state, never waits. */
    private void choose(final PlayerChooseInitialServerEvent event) {
        final Running current = this.running;
        if (current == null) {
            return;
        }
        final Player player = event.getPlayer();
        final String host = JoinSettings.normalizeHost(player.getVirtualHost().map(InetSocketAddress::getHostString).orElse(null));
        final JoinRouter.Decision decision = JoinRouter.choose(current.settings(), host, probe(current.context(), player));
        if (decision.server() != null) {
            current.context().proxy().getServer(decision.server()).ifPresent(event::setInitialServer);
        } else if (decision.source() == JoinRouter.Source.VERSION && decision.versions() != null) {
            current.context().logger().info("{} joined with {}, which no server takes ({}); shown the version screen.",
                player.getUsername(), player.getProtocolVersion().getMostRecentSupportedVersion(), decision.versions());
            player.disconnect(current.context().texts().render(Msg.of("onetwork.join.wrong-version",
                Argument.string("versions", decision.versions()),
                Argument.string("network", current.context().texts().prefixName())), current.context().texts().locale(player)));
        }
    }

    /** The router's view of one player. */
    static JoinRouter.Probe probe(final ModuleContext context, final Player player) {
        final Network network = context.network();
        final int protocol = player.getProtocolVersion().getProtocol();
        return new JoinRouter.Probe() {
            @Override
            public List<String> servers(final String target) {
                return network.resolve(target);
            }

            @Override
            public boolean permitted(final String permission) {
                return player.hasPermission(permission);
            }

            @Override
            public ServerSnapshot state(final String server) {
                return network.state(server);
            }

            @Override
            public boolean accepts(final String server) {
                return network.accepts(server, protocol);
            }

            @Override
            public String versions(final String server) {
                return network.versionsText(server);
            }

            @Override
            public GateDecision gate(final String server) {
                return context.transfers().check(player, server, TransferCause.OTHER);
            }
        };
    }

    /** The router's view for the status line: a player without extra permissions and the newest version. */
    private static JoinRouter.Probe statusProbe(final ModuleContext context) {
        final Network network = context.network();
        return new JoinRouter.Probe() {
            @Override
            public List<String> servers(final String target) {
                return network.resolve(target);
            }

            @Override
            public boolean permitted(final String permission) {
                return false;
            }

            @Override
            public ServerSnapshot state(final String server) {
                return network.state(server);
            }

            @Override
            public boolean accepts(final String server) {
                return true;
            }

            @Override
            public String versions(final String server) {
                return network.versionsText(server);
            }

            @Override
            public GateDecision gate(final String server) {
                return GateDecision.ALLOW;
            }
        };
    }

    private LiteralArgumentBuilder<CommandSource> command() {
        return BrigadierCommand.literalArgumentBuilder(ID)
            .requires(source -> source.hasPermission(Permissions.STATUS))
            .then(BrigadierCommand.literalArgumentBuilder("status")
                .requires(source -> source.hasPermission(Permissions.STATUS))
                .executes(ctx -> {
                    this.status(ctx.getSource());
                    return Command.SINGLE_SUCCESS;
                }));
    }

    private void status(final CommandSource source) {
        final Running current = this.running;
        if (current == null) {
            return;
        }
        final Texts texts = current.context().texts();
        try {
            final Locale locale = texts.locale(source);
            texts.send(source, Msg.of("onetwork.join.status-header"));
            for (final JoinSettings.Target target : current.settings().targets()) {
                texts.send(source, this.targetLine(target, current.context(), texts, locale));
            }
            final String lastResort = current.settings().lastResort();
            texts.send(source, lastResort.isEmpty()
                ? Msg.of("onetwork.join.status-last-resort-none")
                : Msg.of("onetwork.join.status-last-resort", Argument.string("server", lastResort),
                    Argument.component("state", this.state(lastResort, current.context(), texts, locale))));
            if (current.settings().forcedHosts().isEmpty()) {
                texts.send(source, Msg.of("onetwork.join.status-forced-hosts-none"));
            }
            for (final Map.Entry<String, List<JoinSettings.Target>> host : current.settings().forcedHosts().entrySet()) {
                texts.send(source, Msg.of("onetwork.join.status-forced-host", Argument.string("host", host.getKey()),
                    Argument.string("servers", String.join(", ", host.getValue().stream().map(JoinSettings.Target::target).toList()))));
            }
            final JoinRouter.Decision next = JoinRouter.choose(current.settings(), null, statusProbe(current.context()));
            texts.send(source, next.server() == null
                ? Msg.of("onetwork.join.status-next-velocity")
                : Msg.of("onetwork.join.status-next", Argument.string("server", next.server())));
        } catch (final RuntimeException e) {
            current.context().logger().error("/network join status failed", e);
            texts.send(source, Msg.of("onetwork.common.internal-error"));
        }
    }

    private Component targetLine(final JoinSettings.Target target, final ModuleContext context, final Texts texts, final Locale locale) {
        final List<Component> details = new ArrayList<>();
        if (context.network().resolve(target.target()).isEmpty()) {
            details.add(Msg.of("onetwork.join.detail-unregistered"));
        }
        if (!target.permission().isEmpty()) {
            details.add(Msg.of("onetwork.join.detail-permission", Argument.string("permission", target.permission())));
        }
        if (target.whenUnavailable()) {
            details.add(Msg.of("onetwork.join.detail-when-unavailable"));
        }
        return Msg.of("onetwork.join.status-target",
            Argument.string("server", target.target()),
            Argument.component("state", this.state(target.target(), context, texts, locale)),
            Argument.component("details", Component.join(JoinConfiguration.noSeparators(), details)));
    }

    /** A group's state (a server is a group of its own). */
    private Component state(final String name, final ModuleContext context, final Texts texts, final Locale locale) {
        final Network network = context.network();
        if (network.group(name).isPresent()) {
            return ServerStates.of(network.groupState(name), texts.format(), locale);
        }
        return ServerStates.of(network.state(name), texts.format(), locale);
    }

    @Override
    public List<HealthCheck> healthChecks() {
        return List.of(new ServersCheck(), new ReachableCheck());
    }

    /** Every name the join config uses is a group or a server. */
    private final class ServersCheck implements HealthCheck {
        @Override
        public String id() {
            return "servers";
        }

        @Override
        public Result run() {
            final Running current = JoinModule.this.running;
            if (current == null) {
                return Result.ok(Component.translatable("onetwork.status.value.none"));
            }
            final Set<String> names = current.settings().names();
            final List<String> missing = names.stream().filter(name -> current.context().network().resolve(name).isEmpty()).toList();
            final Component value = Component.text(String.join(", ", names));
            return missing.isEmpty() ? Result.ok(value)
                : Result.warn(value, Component.translatable("onetwork.status.reason.unregistered", Argument.string("servers", String.join(", ", missing))));
        }
    }

    /** At least one server of the targets (or the last resort) is online. */
    private final class ReachableCheck implements HealthCheck {
        @Override
        public String id() {
            return "reachable";
        }

        @Override
        public Result run() {
            final Running current = JoinModule.this.running;
            if (current == null) {
                return Result.ok(Component.translatable("onetwork.status.value.none"));
            }
            final List<String> up = new ArrayList<>();
            boolean anyKnown = false;
            for (final String name : current.settings().names()) {
                for (final String server : current.context().network().resolve(name)) {
                    final ServerState state = current.context().network().state(server).state();
                    anyKnown |= state != ServerState.UNKNOWN;
                    if (state == ServerState.ONLINE && !up.contains(server)) {
                        up.add(server);
                    }
                }
            }
            if (!up.isEmpty()) {
                return Result.ok(Component.text(String.join(", ", up)));
            }
            return anyKnown
                ? Result.warn(Component.translatable("onetwork.status.value.none"), Component.translatable("onetwork.join.reason.none-reachable"))
                : Result.ok(Component.translatable("onetwork.server.state.unknown"));
        }
    }
}
