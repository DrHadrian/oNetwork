package de.drhadrian.oNetwork;

import com.google.inject.Inject;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent;
import com.velocitypowered.api.event.proxy.ProxyShutdownEvent;
import com.velocitypowered.api.plugin.Plugin;
import com.velocitypowered.api.plugin.PluginContainer;
import com.velocitypowered.api.plugin.PluginDescription;
import com.velocitypowered.api.plugin.annotation.DataDirectory;
import com.velocitypowered.api.proxy.ProxyServer;
import de.drhadrian.oNetwork.core.VelocityBridge;
import de.drhadrian.oNetwork.module.fallback.FallbackModule;
import de.drhadrian.oNetwork.module.join.JoinModule;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;

import java.nio.file.Path;
import java.util.List;

/** The Velocity entry point: starts the core with the built-in modules and stops it on shutdown. */
@Plugin(
    id = "onetwork",
    name = "oNetwork",
    version = BuildConstants.VERSION,
    description = "o-net's network plugin: where players land, and no disconnect screen when a server restarts or crashes.",
    authors = {"DrHadrian"}
)
public final class ONetworkPlugin {

    private final ProxyServer proxy;
    private final Logger logger;
    private final Path dataDirectory;
    private @Nullable ONetworkCore core;

    @Inject
    public ONetworkPlugin(final ProxyServer proxy, final Logger logger, final @DataDirectory Path dataDirectory) {
        this.proxy = proxy;
        this.logger = logger;
        this.dataDirectory = dataDirectory;
    }

    @Subscribe
    public void onInitialize(final ProxyInitializeEvent event) {
        final PluginDescription description = this.proxy.getPluginManager().fromInstance(this)
            .map(PluginContainer::getDescription)
            .orElseThrow(() -> new IllegalStateException("Velocity doesn't know the oNetwork plugin instance"));
        final ONetworkCore.PluginMeta meta = new ONetworkCore.PluginMeta(
            description.getName().orElse("oNetwork"),
            description.getVersion().orElse(BuildConstants.VERSION),
            description.getAuthors());
        final ONetworkCore started = new ONetworkCore(this.proxy, this, this.logger, this.dataDirectory, meta,
            List.of(new JoinModule(), new FallbackModule()), new VelocityBridge(this.proxy, this));
        this.core = started;
        started.start();
    }

    @Subscribe
    public void onShutdown(final ProxyShutdownEvent event) {
        final ONetworkCore running = this.core;
        if (running != null) {
            running.stop();
            this.core = null;
        }
    }
}
