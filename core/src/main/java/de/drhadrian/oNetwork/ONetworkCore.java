package de.drhadrian.oNetwork;

import com.velocitypowered.api.command.BrigadierCommand;
import com.velocitypowered.api.command.CommandManager;
import com.velocitypowered.api.command.CommandMeta;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.server.PingOptions;
import de.drhadrian.oNetwork.api.config.ConfigProblem;
import de.drhadrian.oNetwork.api.health.HealthCheck;
import de.drhadrian.oNetwork.api.module.Module;
import de.drhadrian.oNetwork.api.module.TaskHandle;
import de.drhadrian.oNetwork.api.server.Reachability;
import de.drhadrian.oNetwork.command.NetworkCommand;
import de.drhadrian.oNetwork.config.ConfigFile;
import de.drhadrian.oNetwork.config.MainConfig;
import de.drhadrian.oNetwork.config.YamlFiles;
import de.drhadrian.oNetwork.core.CommandTree;
import de.drhadrian.oNetwork.core.ModuleContextImpl;
import de.drhadrian.oNetwork.core.ModuleRegistry;
import de.drhadrian.oNetwork.core.ProxyBridge;
import de.drhadrian.oNetwork.core.ServerStatusTracker;
import de.drhadrian.oNetwork.core.ServiceRegistry;
import de.drhadrian.oNetwork.bridge.BridgeListener;
import de.drhadrian.oNetwork.bridge.BridgeService;
import de.drhadrian.oNetwork.bridge.BridgeSigner;
import de.drhadrian.oNetwork.health.HealthReport;
import de.drhadrian.oNetwork.motd.MotdListener;
import de.drhadrian.oNetwork.network.NetworkImpl;
import de.drhadrian.oNetwork.pelican.PelicanClient;
import de.drhadrian.oNetwork.state.ServerStates;
import de.drhadrian.oNetwork.transfer.AdaptiveRate;
import de.drhadrian.oNetwork.transfer.PlayerDirectory;
import de.drhadrian.oNetwork.transfer.TransferServiceImpl;
import de.drhadrian.oNetwork.health.HealthRunner;
import de.drhadrian.oNetwork.text.Lang;
import de.drhadrian.oNetwork.text.TextsImpl;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.translation.Argument;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

/**
 * oNetwork's core: loads the config and lang files, runs the module system, the {@code /network}
 * command, the server pings and the health checks. Velocity-independent parts live in their own
 * classes so they can be tested without a proxy.
 */
public final class ONetworkCore {

    /** The plugin's metadata (from velocity-plugin.json at runtime). */
    public record PluginMeta(String name, String version, List<String> authors) {
    }

    /** Proxy versions oNetwork was tested with (prefix of Velocity's version string). */
    static final String TESTED_PROXY = "4.4.";
    /** The modules that are on when config.yml doesn't say otherwise. */
    private static final Set<String> DEFAULT_ON = Set.of("join", "fallback");

    private final ProxyServer proxy;
    private final Object plugin;
    private final Logger logger;
    private final Path folder;
    private final PluginMeta meta;
    private final List<Module> modules;
    private final ProxyBridge bridge;
    private final TextsImpl texts = new TextsImpl();
    private final Lang lang;
    private final CommandTree commandTree = new CommandTree();
    private final ServiceRegistry services = new ServiceRegistry();
    private final String environment;
    private volatile MainConfig config;
    private @Nullable ServerStatusTracker servers;
    private @Nullable ModuleRegistry registry;
    private @Nullable TaskHandle pingTask;
    private @Nullable TaskHandle tickTask;
    private @Nullable TaskHandle pelicanTask;
    private final Clock clock = Clock.systemUTC();
    private @Nullable ServerStates states;
    private @Nullable NetworkImpl network;
    private @Nullable TransferServiceImpl transfers;
    private @Nullable BridgeService bridgeService;
    private @Nullable Runnable bridgeUninstall;
    private @Nullable Runnable motdUninstall;
    private volatile @Nullable PelicanClient pelican;
    private @Nullable CommandMeta commandMeta;
    private final Object commandLock = new Object();
    private final Object lifecycleLock = new Object();
    private volatile boolean running;

    public ONetworkCore(final ProxyServer proxy, final Object plugin, final Logger logger, final Path folder,
                        final PluginMeta meta, final List<Module> modules, final ProxyBridge bridge) {
        this.proxy = proxy;
        this.plugin = plugin;
        this.logger = logger;
        this.folder = folder;
        this.meta = meta;
        this.modules = List.copyOf(modules);
        this.bridge = bridge;
        this.lang = new Lang(folder, logger);
        this.environment = environment(System.getProperty("onet.env"), System.getenv("ONET_ENV"));
        this.config = this.readConfig();
    }

    /** {@code -Donet.env} wins over {@code ONET_ENV}; blank means none. */
    static String environment(final @Nullable String property, final @Nullable String variable) {
        final String value = property != null && !property.isBlank() ? property : variable;
        return value == null ? "" : value.strip().toLowerCase(Locale.ROOT);
    }

    private MainConfig readConfig() {
        final ConfigFile file = ConfigFile.load(this.folder, MainConfig.FILE, ConfigFile.bundled(ONetworkCore.class, "config.yml"),
            Set.of("groups", "pelican.servers"), this.logger);
        final Set<String> ids = new LinkedHashSet<>();
        this.modules.forEach(module -> ids.add(module.info().id()));
        final Set<String> registered = new java.util.TreeSet<>();
        this.proxy.getAllServers().forEach(server -> registered.add(server.getServerInfo().getName()));
        final MainConfig read = MainConfig.read(file.values(), ids, DEFAULT_ON, registered);
        ConfigFile.logProblems(read.values().problems(), this.logger);
        return read;
    }

    /** Starts everything; the modules come last, so they find a working core. */
    public void start() {
        synchronized (this.lifecycleLock) {
            this.texts.defaultLocale(this.config.defaultLocale());
            this.texts.prefixName(this.config.prefixName());
            this.lang.load(this.config.prefixName());
            final ServerStatusTracker tracker = new ServerStatusTracker(this::ping, name -> this.proxy.getServer(name).isPresent(),
                this.clock, this.logger);
            this.servers = tracker;
            final ServerStates serverStates = new ServerStates(this.config.states(), this.clock, this.logger);
            this.states = serverStates;
            final NetworkImpl net = new NetworkImpl(serverStates, name -> this.proxy.getServer(name).isPresent(), this.logger);
            net.groups(this.config.groups());
            this.network = net;
            // F6: during a countdown failed pings count only with nobody connected through the proxy.
            tracker.onResult((server, result) -> serverStates.ping(server, result,
                this.proxy.getServer(server).map(registered -> registered.getPlayersConnected().size()).orElse(0)));
            final TransferServiceImpl moves = new TransferServiceImpl(net, PlayerDirectory.velocity(this.proxy),
                new AdaptiveRate(this.config.transferRate(), this.config.adaptiveRate()), this.clock, this.logger);
            moves.pingInterval(this.config.pingInterval());
            this.transfers = moves;
            final BridgeSigner signer = BridgeSigner.of(System.getenv(BridgeSigner.SECRET_VARIABLE));
            if (signer == null) {
                this.logger.warn("{} is not set (or shorter than {} characters): /network restart and /network stop can't reach the bridges. "
                    + "/network start and everything else work.", BridgeSigner.SECRET_VARIABLE, BridgeSigner.MIN_SECRET_LENGTH);
            }
            final BridgeService bridgeServer = new BridgeService(net, name -> this.proxy.getServer(name).isPresent(),
                BridgeListener.sender(this.proxy), signer, new BridgeService.Power() {
                    @Override
                    public boolean canPower(final String server) {
                        final PelicanClient client = ONetworkCore.this.pelican;
                        return client != null && client.canPower(server);
                    }

                    @Override
                    public java.util.concurrent.CompletableFuture<PelicanClient.PowerResult> power(final String server,
                                                                                                    final PelicanClient.Signal signal) {
                        final PelicanClient client = ONetworkCore.this.pelican;
                        return client == null
                            ? java.util.concurrent.CompletableFuture.completedFuture(new PelicanClient.PowerResult(false, "Pelican is off"))
                            : client.power(server, signal);
                    }
                }, this.clock, this.logger);
            this.bridgeService = bridgeServer;
            net.listenStates(bridgeServer::stateChanged);
            this.bridgeUninstall = BridgeListener.install(this.proxy, this.bridge, bridgeServer);
            this.motdUninstall = MotdListener.install(this.bridge, net, this.texts, () -> this.config.motdLine()
                && !this.proxy.getPluginManager().isLoaded(MotdListener.MAINTENANCE_PLUGIN));
            this.watchAll(tracker);
            this.schedulePings();
            this.startPelican();
            this.tickTask = this.bridge.schedule(Duration.ofSeconds(1), Duration.ofSeconds(1), this::tick);
            final ModuleContextImpl.Shared shared = new ModuleContextImpl.Shared(this.proxy, this.bridge, this.commandTree,
                this.services, tracker, this.texts, this.environment, net, moves);
            this.registry = new ModuleRegistry(this.modules, module -> this.createContext(module, shared), this.logger);
            this.commandTree.onChange(this::registerCommand);
            this.registerCommand();
            this.running = true;
            this.registry.start(this::wanted);
            this.logStartupChecks();
            this.logger.info("{} {} enabled.", this.meta.name(), this.meta.version());
        }
    }

    /** The core watches every server of velocity.toml (pings feed the server states). */
    private void watchAll(final ServerStatusTracker tracker) {
        tracker.unwatch("core");
        final List<String> all = this.proxy.getAllServers().stream().map(server -> server.getServerInfo().getName()).sorted().toList();
        tracker.watch("core", all);
        final ServerStates current = this.states;
        if (current != null) {
            current.retain(new java.util.HashSet<>(all));
        }
    }

    private void startPelican() {
        final PelicanClient old = this.pelican;
        if (old != null) {
            old.close();
        }
        final TaskHandle oldTask = this.pelicanTask;
        if (oldTask != null) {
            oldTask.cancel();
        }
        final ServerStates current = this.states;
        if (current == null) {
            return;
        }
        final PelicanClient client = new PelicanClient(this.config.pelican(), System.getenv(PelicanClient.KEY_VARIABLE), current, this.clock, this.logger);
        this.pelican = client;
        if (client.active()) {
            final Duration interval = this.config.pelican().interval();
            this.pelicanTask = this.bridge.schedule(Duration.ofSeconds(1), interval, () -> {
                try {
                    client.poll();
                } catch (final RuntimeException e) {
                    this.logger.error("Asking Pelican failed", e);
                }
            });
        }
    }

    /** Every second: the time-based state rules, a transfer wave, the bridge's state push. */
    private void tick() {
        this.step("updating server states", () -> {
            if (this.states != null) {
                this.states.tick();
            }
        });
        this.step("moving players", () -> {
            if (this.transfers != null) {
                this.transfers.tick();
            }
        });
        this.step("sending server states", () -> {
            if (this.bridgeService != null) {
                this.bridgeService.tick();
            }
        });
    }

    private boolean wanted(final String id) {
        return this.config.modules().getOrDefault(id, false);
    }

    private CompletableFuture<Reachability> ping(final String server) {
        final Duration timeout = this.config.pingTimeout();
        return this.proxy.getServer(server)
            .map(registered -> registered.ping(PingOptions.builder().timeout(timeout).build())
                .handle((ping, error) -> {
                    if (error != null || ping == null) {
                        return Reachability.down(Clock.systemUTC().instant());
                    }
                    final int protocol = ping.getVersion() == null ? -1 : ping.getVersion().getProtocol();
                    final String version = ping.getVersion() == null ? null : ping.getVersion().getName();
                    return ping.getPlayers()
                        .map(players -> Reachability.up(players.getOnline(), players.getMax(), protocol, version, Clock.systemUTC().instant()))
                        .orElseGet(() -> Reachability.up(0, 0, protocol, version, Clock.systemUTC().instant()));
                }))
            .orElseGet(() -> CompletableFuture.completedFuture(Reachability.down(Clock.systemUTC().instant())));
    }

    private void schedulePings() {
        final TaskHandle old = this.pingTask;
        if (old != null) {
            old.cancel();
        }
        final ServerStatusTracker tracker = this.servers;
        if (tracker != null) {
            final Duration interval = this.config.pingInterval();
            this.pingTask = this.bridge.schedule(interval, interval, () -> {
                try {
                    tracker.pingAll();
                } catch (final RuntimeException e) {
                    this.logger.error("Pinging the servers failed", e);
                }
            });
        }
    }

    private ModuleContextImpl createContext(final Module module, final ModuleContextImpl.Shared shared) {
        final String id = module.info().id();
        final Logger moduleLogger = LoggerFactory.getLogger(this.meta.name() + "/" + id);
        final String relative = "modules/" + id + "/config.yml";
        final ConfigFile file = ConfigFile.load(this.folder, relative,
            ConfigFile.bundled(module.getClass(), "onetwork/modules/" + id + "/config.yml"), module.freeFormConfigSections(), moduleLogger);
        file.values().onProblem(problem -> moduleLogger.warn(problem.describe()));
        return new ModuleContextImpl(module.info(), shared, moduleLogger, file.values(), this.folder.resolve("modules").resolve(id));
    }

    /** (Re)registers {@code /network} with the current module subtrees. */
    private void registerCommand() {
        synchronized (this.commandLock) {
            if (!this.running && this.commandMeta != null) {
                return;
            }
            final CommandManager manager = this.proxy.getCommandManager();
            final BrigadierCommand command = new NetworkCommand(this).build(this.commandTree.subtrees());
            final CommandMeta old = this.commandMeta;
            if (old != null) {
                manager.unregister(old);
            }
            final CommandMeta fresh = manager.metaBuilder(command).plugin(this.plugin).build();
            manager.register(fresh, command);
            this.commandMeta = fresh;
        }
    }

    /** Stops everything; each step on its own, so one failure can't skip the others. */
    public void stop() {
        synchronized (this.lifecycleLock) {
            this.running = false;
            this.step("stopping the modules", () -> {
                if (this.registry != null) {
                    this.registry.stopAll();
                }
            });
            this.step("stopping transfers", () -> {
                if (this.transfers != null) {
                    this.transfers.cancelAll();
                }
            });
            this.step("stopping the core tasks", () -> {
                if (this.tickTask != null) {
                    this.tickTask.cancel();
                    this.tickTask = null;
                }
                if (this.pelicanTask != null) {
                    this.pelicanTask.cancel();
                    this.pelicanTask = null;
                }
            });
            this.step("closing the Pelican client", () -> {
                final PelicanClient client = this.pelican;
                if (client != null) {
                    client.close();
                }
            });
            this.step("removing the bridge channel", () -> {
                if (this.bridgeUninstall != null) {
                    this.bridgeUninstall.run();
                    this.bridgeUninstall = null;
                }
            });
            this.step("removing the MOTD line", () -> {
                if (this.motdUninstall != null) {
                    this.motdUninstall.run();
                    this.motdUninstall = null;
                }
            });
            this.step("stopping the server pings", () -> {
                if (this.pingTask != null) {
                    this.pingTask.cancel();
                    this.pingTask = null;
                }
            });
            this.step("removing /network", () -> {
                synchronized (this.commandLock) {
                    if (this.commandMeta != null) {
                        this.proxy.getCommandManager().unregister(this.commandMeta);
                        this.commandMeta = null;
                    }
                }
            });
            this.step("removing the language files", this.lang::unload);
            this.logger.info("{} {} disabled.", this.meta.name(), this.meta.version());
        }
    }

    private void step(final String what, final Runnable step) {
        try {
            step.run();
        } catch (final RuntimeException | LinkageError e) {
            this.logger.error("Error while {}", what, e);
        }
    }

    /**
     * {@code /network reload}: config.yml and the lang files are read again, the module set is
     * restarted with fresh module configs, then the fast checks run.
     */
    public HealthReport reload() {
        synchronized (this.lifecycleLock) {
            this.config = this.readConfig();
            this.texts.defaultLocale(this.config.defaultLocale());
            this.texts.prefixName(this.config.prefixName());
            this.lang.load(this.config.prefixName());
            if (this.network != null) {
                this.network.groups(this.config.groups());
            }
            if (this.states != null) {
                this.states.settings(this.config.states());
            }
            if (this.transfers != null) {
                this.transfers.rate(new AdaptiveRate(this.config.transferRate(), this.config.adaptiveRate()));
                this.transfers.pingInterval(this.config.pingInterval());
            }
            if (this.servers != null) {
                this.watchAll(this.servers);
            }
            this.schedulePings();
            this.startPelican();
            this.registry().restart(this::wanted);
            final HealthReport report = this.report(true);
            this.logReport(report, "Reload checks");
            return report;
        }
    }

    /** Saves whether a module is on in config.yml (keeping the file's comments); false if it couldn't be saved. */
    public boolean saveModuleEnabled(final String id, final boolean enabled) {
        try {
            YamlFiles.set(this.folder.resolve(MainConfig.FILE), List.of("modules", id, "enabled"), enabled);
            this.config = this.readConfig();
            return true;
        } catch (final IOException | RuntimeException e) {
            this.logger.error("Couldn't save modules.{}.enabled = {} in config.yml", id, enabled, e);
            return false;
        }
    }

    /** Runs the checks: the core's, then each module's (only enabled modules run their own checks). */
    public HealthReport report(final boolean fastOnly) {
        final long started = System.nanoTime();
        final List<HealthReport.Line> core = HealthRunner.run(this.coreChecks(), "onetwork.status.check.", fastOnly, this.logger);
        final List<HealthReport.ModuleGroup> groups = new ArrayList<>();
        final ModuleRegistry modules = this.registry();
        for (final ModuleRegistry.Status status : modules.statuses()) {
            final String id = status.info().id();
            final List<HealthReport.Line> lines = new ArrayList<>();
            if (status.state() == ModuleRegistry.State.ENABLED) {
                modules.config(id).ifPresent(config -> lines.add(new HealthReport.Line(
                    Component.translatable("onetwork.status.check.module-config"), configResult(config.problems()))));
                final List<HealthCheck> checks = modules.module(id).map(Module::healthChecks).orElse(List.of());
                lines.addAll(HealthRunner.run(checks, "onetwork." + id + ".check.", fastOnly, this.logger));
            }
            groups.add(new HealthReport.ModuleGroup(id, status.info().name(), status.info().version(),
                status.state().name().toLowerCase(Locale.ROOT), status.reason(), lines));
        }
        return new HealthReport(core, groups, Duration.ofNanos(System.nanoTime() - started));
    }

    private static HealthCheck.Result configResult(final List<ConfigProblem> problems) {
        if (problems.isEmpty()) {
            return HealthCheck.Result.ok(Component.translatable("onetwork.status.value.ok"));
        }
        return HealthCheck.Result.warn(
            Component.translatable("onetwork.status.value.invalid-values", Argument.numeric("count", problems.size())),
            Component.text(problems.getFirst().describe() + (problems.size() > 1 ? " (+" + (problems.size() - 1) + " more in the console)" : "")));
    }

    private List<HealthCheck> coreChecks() {
        return List.of(
            check("version", () -> {
                final String proxyVersion = this.proxy.getVersion().getName() + " " + this.proxy.getVersion().getVersion();
                final Component value = Component.translatable("onetwork.status.value.version",
                    Argument.string("version", this.meta.version()), Argument.string("proxy", proxyVersion));
                return this.proxy.getVersion().getVersion().startsWith(TESTED_PROXY)
                    ? HealthCheck.Result.ok(value)
                    : HealthCheck.Result.warn(value, Component.translatable("onetwork.status.reason.untested-proxy",
                        Argument.string("tested", TESTED_PROXY + "x")));
            }),
            check("config", () -> configResult(this.config.values().problems())),
            check("languages", () -> {
                final List<String> codes = this.lang.locales().stream().map(Locale::toString).toList();
                final Component value = Component.text(String.join(", ", codes));
                final List<String> problems = this.lang.problems();
                return problems.isEmpty() ? HealthCheck.Result.ok(value)
                    : HealthCheck.Result.warn(value, Component.text(problems.getFirst()
                        + (problems.size() > 1 ? " (+" + (problems.size() - 1) + " more in the console)" : "")));
            }),
            check("modules", () -> {
                final List<ModuleRegistry.Status> statuses = this.registry().statuses();
                final long enabled = statuses.stream().filter(status -> status.state() == ModuleRegistry.State.ENABLED).count();
                final Component value = Component.translatable("onetwork.status.value.modules",
                    Argument.numeric("enabled", enabled), Argument.numeric("total", statuses.size()));
                final List<String> cycles = statuses.stream()
                    .filter(status -> status.reason() != null && status.reason().startsWith("dependency cycle"))
                    .map(status -> status.info().id()).toList();
                return cycles.isEmpty() ? HealthCheck.Result.ok(value)
                    : HealthCheck.Result.fail(value, Component.translatable("onetwork.status.reason.cycle",
                        Argument.string("modules", String.join(", ", cycles))));
            }),
            check("groups", () -> {
                final NetworkImpl net = this.network();
                final long configured = net.groups().stream().filter(group -> !(group.servers().size() == 1
                    && group.servers().getFirst().equals(group.name()) && group.displayName().equals(group.name()))).count();
                return HealthCheck.Result.ok(Component.translatable("onetwork.status.value.groups",
                    Argument.numeric("groups", net.groups().size()), Argument.numeric("configured", configured)));
            }),
            check("server-states", () -> {
                final List<String> warnings = new ArrayList<>();
                for (final var snapshot : this.network().states()) {
                    final List<String> found = this.network().stateStore().warnings(snapshot.server());
                    if (!found.isEmpty()) {
                        warnings.add(snapshot.server() + ": " + found.getLast());
                    }
                }
                final Component value = Component.translatable("onetwork.status.value.servers", Argument.numeric("count", this.network().states().size()));
                return warnings.isEmpty() ? HealthCheck.Result.ok(value)
                    : HealthCheck.Result.warn(value, Component.text(warnings.getFirst() + (warnings.size() > 1 ? " (+" + (warnings.size() - 1) + " more)" : "")));
            }),
            check("bridge", () -> {
                final BridgeService service = this.bridgeService();
                final List<BridgeService.Status> statuses = service.status();
                final long talking = statuses.stream().filter(status -> status.bridgeVersion() != null).count();
                final long dropped = statuses.stream().mapToLong(BridgeService.Status::droppedTotal).sum();
                final Component value = Component.translatable("onetwork.status.value.bridge", Argument.numeric("servers", talking),
                    Argument.numeric("dropped", dropped), Argument.numeric("players", service.playerMessagesDropped()));
                final List<String> problems = new ArrayList<>();
                if (!service.canSign()) {
                    problems.add(BridgeSigner.SECRET_VARIABLE + " is not set: no restart or stop countdowns");
                }
                for (final BridgeService.Status status : statuses) {
                    if (Boolean.FALSE.equals(status.requests())) {
                        problems.add(status.server() + ": its bridge doesn't take requests (" + status.requestsWhy() + ")");
                    }
                }
                for (final BridgeService.Status status : statuses) {
                    if (status.nameWarning() != null) {
                        problems.add(status.server() + ": " + status.nameWarning());
                    }
                    if (status.droppedTotal() > 0) {
                        final List<String> counts = new ArrayList<>();
                        status.dropped().forEach((problem, count) -> {
                            if (count > 0) {
                                counts.add(count + " " + problem.name().toLowerCase(Locale.ROOT).replace('_', ' '));
                            }
                        });
                        if (status.rateLimited() > 0) {
                            counts.add(status.rateLimited() + " over the rate limit");
                        }
                        problems.add(status.server() + ": dropped " + String.join(", ", counts));
                    }
                }
                return problems.isEmpty() ? HealthCheck.Result.ok(value)
                    : HealthCheck.Result.warn(value, Component.text(problems.getFirst() + (problems.size() > 1 ? " (+" + (problems.size() - 1) + " more)" : "")));
            }),
            check("pelican", () -> {
                final PelicanClient client = this.pelican;
                if (client == null || !client.settings().enabled()) {
                    return HealthCheck.Result.ok(Component.translatable("onetwork.status.value.inactive"));
                }
                final PelicanClient.Status status = client.status();
                final Component value = Component.translatable("onetwork.status.value.pelican",
                    Argument.numeric("servers", status.servers().size()), Argument.numeric("requests", status.requestsPerMinute()));
                if (status.problem() != null) {
                    return HealthCheck.Result.fail(value, Component.text(status.problem()));
                }
                if (status.pausedUntil() != null) {
                    return HealthCheck.Result.warn(value, Component.text("paused after HTTP 429 until " + status.pausedUntil()));
                }
                final List<String> errors = status.servers().stream().filter(server -> server.error() != null)
                    .map(server -> server.server() + ": " + server.error()).toList();
                return errors.isEmpty() ? HealthCheck.Result.ok(value)
                    : HealthCheck.Result.warn(value, Component.text(errors.getFirst() + (errors.size() > 1 ? " (+" + (errors.size() - 1) + " more)" : "")));
            }),
            check("environment", () -> {
                if (this.environment.isEmpty()) {
                    return HealthCheck.Result.ok(Component.translatable("onetwork.status.value.none"));
                }
                final Component value = Component.text(this.environment);
                return this.environment.equals("production") || this.environment.equals("staging")
                    ? HealthCheck.Result.ok(value)
                    : HealthCheck.Result.warn(value, Component.translatable("onetwork.status.reason.unknown-environment"));
            })
        );
    }

    private static HealthCheck check(final String id, final CheckBody body) {
        return new HealthCheck() {
            @Override
            public String id() {
                return id;
            }

            @Override
            public Result run() throws Exception {
                return body.run();
            }
        };
    }

    @FunctionalInterface
    private interface CheckBody {
        HealthCheck.Result run() throws Exception;
    }

    private void logStartupChecks() {
        this.logReport(this.report(true), "Startup checks");
    }

    private void logReport(final HealthReport report, final String title) {
        this.logger.info("{}: {} OK, {} {}, {} failed ({} ms)", title, report.ok(), report.warnings(),
            report.warnings() == 1 ? "warning" : "warnings", report.failed(), report.took().toMillis());
        for (final HealthReport.Line line : report.core()) {
            this.logLine("", line);
        }
        for (final HealthReport.ModuleGroup group : report.modules()) {
            if (group.reason() != null) {
                this.logger.warn("Module {} is {}: {}", group.id(), group.state(), group.reason());
            }
            for (final HealthReport.Line line : group.lines()) {
                this.logLine(group.id() + ": ", line);
            }
        }
    }

    private void logLine(final String prefix, final HealthReport.Line line) {
        final HealthCheck.Result result = line.result();
        if (result.state() == HealthCheck.State.OK) {
            return;
        }
        final String text = prefix + this.texts.plain(line.name()) + ": " + this.texts.plain(result.value())
            + (result.reason() == null ? "" : " - " + this.texts.plain(result.reason()));
        if (result.state() == HealthCheck.State.FAIL) {
            this.logger.error(text);
        } else {
            this.logger.warn(text);
        }
    }

    public ProxyServer proxy() {
        return this.proxy;
    }

    public Logger logger() {
        return this.logger;
    }

    public TextsImpl texts() {
        return this.texts;
    }

    public PluginMeta meta() {
        return this.meta;
    }

    public ModuleRegistry registry() {
        final ModuleRegistry current = this.registry;
        if (current == null) {
            throw new IllegalStateException("oNetwork is not started");
        }
        return current;
    }

    public NetworkImpl network() {
        return java.util.Objects.requireNonNull(this.network, "oNetwork is not started");
    }

    public TransferServiceImpl transfers() {
        return java.util.Objects.requireNonNull(this.transfers, "oNetwork is not started");
    }

    public BridgeService bridgeService() {
        return java.util.Objects.requireNonNull(this.bridgeService, "oNetwork is not started");
    }

    public @Nullable PelicanClient pelican() {
        return this.pelican;
    }

    /** The main config in effect. */
    public MainConfig config() {
        return this.config;
    }
}
