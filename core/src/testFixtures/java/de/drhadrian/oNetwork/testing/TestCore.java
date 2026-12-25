package de.drhadrian.oNetwork.testing;

import com.velocitypowered.api.proxy.ProxyServer;
import de.drhadrian.oNetwork.api.module.Module;
import de.drhadrian.oNetwork.api.server.Reachability;
import de.drhadrian.oNetwork.config.YamlFiles;
import de.drhadrian.oNetwork.config.YamlValues;
import de.drhadrian.oNetwork.core.CommandTree;
import de.drhadrian.oNetwork.core.ModuleContextImpl;
import de.drhadrian.oNetwork.core.ServerStatusTracker;
import de.drhadrian.oNetwork.core.ServiceRegistry;
import de.drhadrian.oNetwork.text.Lang;
import de.drhadrian.oNetwork.text.TextsImpl;
import org.jspecify.annotations.Nullable;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.time.Clock;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The shared parts of a core without a proxy: fake bridge, command tree, services, server states
 * the test sets directly, and the real texts (optionally with the real lang files loaded).
 */
public final class TestCore {

    public final FakeBridge bridge = new FakeBridge();
    public final CommandTree commands = new CommandTree();
    public final ServiceRegistry services = new ServiceRegistry();
    /** What a ping of each server finds; missing servers count as unknown. */
    public final Map<String, Reachability> states = new ConcurrentHashMap<>();
    /** Servers Velocity "knows". */
    public final Set<String> registered = ConcurrentHashMap.newKeySet();
    public final ServerStatusTracker servers;
    public final TextsImpl texts = new TextsImpl();
    private final @Nullable ProxyServer proxy;

    /** @param proxy a mock proxy for modules that read players or servers (may be null when unused) */
    public TestCore(final @Nullable ProxyServer proxy) {
        this.proxy = proxy;
        this.servers = new ServerStatusTracker(
            server -> CompletableFuture.completedFuture(this.states.getOrDefault(server, Reachability.unknown())),
            this.registered::contains, Clock.systemUTC(), LoggerFactory.getLogger("test"));
    }

    /** Loads the real lang files (from a temp folder) into the global translator. */
    public Lang loadLang(final Path folder) {
        final Lang lang = new Lang(folder, LoggerFactory.getLogger("test"));
        lang.load("Network");
        return lang;
    }

    /** Sets a server's state and refreshes the tracker. */
    public void state(final String server, final Reachability reachability) {
        this.registered.add(server);
        this.states.put(server, reachability);
        this.servers.pingAll();
    }

    /** A context for {@code module} with this config text (YAML). */
    public ModuleContextImpl context(final Module module, final String configYaml, final Path folder) {
        final ModuleContextImpl.Shared shared = new ModuleContextImpl.Shared(this.proxy, this.bridge, this.commands, this.services,
            this.servers, this.texts, "");
        final YamlValues values = new YamlValues("modules/" + module.info().id() + "/config.yml", YamlFiles.values(configYaml));
        return new ModuleContextImpl(module.info(), shared, LoggerFactory.getLogger("test/" + module.info().id()), values, folder);
    }

    /** The module's bundled default config. */
    public static String bundledConfig(final Module module) {
        return de.drhadrian.oNetwork.config.ConfigFile.bundled(module.getClass(), "onetwork/modules/" + module.info().id() + "/config.yml");
    }
}
