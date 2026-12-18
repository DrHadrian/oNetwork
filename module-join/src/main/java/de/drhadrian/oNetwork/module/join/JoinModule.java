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
import de.drhadrian.oNetwork.api.server.Reachability;
import de.drhadrian.oNetwork.api.server.ServerStatus;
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
        "Decides where players land when they connect.", "1.0.0", List.of());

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
        for (final String server : settings.servers()) {
            if (!context.servers().registered(server)) {
                context.logger().warn("Server {} from the join config isn't in velocity.toml [servers]; targets naming it are skipped.", server);
            }
        }
        context.servers().watch(settings.servers());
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
        final ServerStatus servers = current.context().servers();
        final JoinRouter.Decision decision = JoinRouter.choose(current.settings(), host, player::hasPermission, servers::of, servers::registered);
        if (decision.server() != null) {
            current.context().proxy().getServer(decision.server()).ifPresent(event::setInitialServer);
        }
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
            final ServerStatus servers = current.context().servers();
            texts.send(source, Msg.of("onetwork.join.status-header"));
            for (final JoinSettings.Target target : current.settings().targets()) {
                texts.send(source, this.targetLine(target, servers, texts, locale));
            }
            final String lastResort = current.settings().lastResort();
            texts.send(source, lastResort.isEmpty()
                ? Msg.of("onetwork.join.status-last-resort-none")
                : Msg.of("onetwork.join.status-last-resort", Argument.string("server", lastResort),
                    Argument.component("state", this.state(lastResort, servers, texts, locale))));
            if (current.settings().forcedHosts().isEmpty()) {
                texts.send(source, Msg.of("onetwork.join.status-forced-hosts-none"));
            }
            for (final Map.Entry<String, List<JoinSettings.Target>> host : current.settings().forcedHosts().entrySet()) {
                texts.send(source, Msg.of("onetwork.join.status-forced-host", Argument.string("host", host.getKey()),
                    Argument.string("servers", String.join(", ", host.getValue().stream().map(JoinSettings.Target::server).toList()))));
            }
            final JoinRouter.Decision next = JoinRouter.choose(current.settings(), null, permission -> false, servers::of, servers::registered);
            texts.send(source, next.server() == null
                ? Msg.of("onetwork.join.status-next-velocity")
                : Msg.of("onetwork.join.status-next", Argument.string("server", next.server())));
        } catch (final RuntimeException e) {
            current.context().logger().error("/network join status failed", e);
            texts.send(source, Msg.of("onetwork.common.internal-error"));
        }
    }

    private Component targetLine(final JoinSettings.Target target, final ServerStatus servers, final Texts texts, final Locale locale) {
        final List<Component> details = new ArrayList<>();
        if (!servers.registered(target.server())) {
            details.add(Msg.of("onetwork.join.detail-unregistered"));
        }
        if (!target.permission().isEmpty()) {
            details.add(Msg.of("onetwork.join.detail-permission", Argument.string("permission", target.permission())));
        }
        if (target.whenUnavailable()) {
            details.add(Msg.of("onetwork.join.detail-when-unavailable"));
        }
        return Msg.of("onetwork.join.status-target",
            Argument.string("server", target.server()),
            Argument.component("state", this.state(target.server(), servers, texts, locale)),
            Argument.component("details", Component.join(JoinConfiguration.noSeparators(), details)));
    }

    private Component state(final String server, final ServerStatus servers, final Texts texts, final Locale locale) {
        return ServerStates.of(servers.of(server), texts.format(), locale);
    }

    @Override
    public List<HealthCheck> healthChecks() {
        return List.of(new ServersCheck(), new ReachableCheck());
    }

    /** Every server the join config names exists in velocity.toml. */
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
            final Set<String> servers = current.settings().servers();
            final List<String> missing = servers.stream().filter(server -> !current.context().servers().registered(server)).toList();
            final Component value = Component.text(String.join(", ", servers));
            return missing.isEmpty() ? Result.ok(value)
                : Result.warn(value, Component.translatable("onetwork.status.reason.unregistered", Argument.string("servers", String.join(", ", missing))));
        }
    }

    /** At least one target (or the last resort) answered the last ping. */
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
            for (final String server : current.settings().servers()) {
                final Reachability reachability = current.context().servers().of(server);
                anyKnown |= reachability.state() != Reachability.State.UNKNOWN;
                if (reachability.state() == Reachability.State.UP) {
                    up.add(server);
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
