package de.drhadrian.oNetwork.api.module;

import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.event.EventHandler;
import com.velocitypowered.api.proxy.ProxyServer;
import de.drhadrian.oNetwork.api.config.ModuleConfig;
import de.drhadrian.oNetwork.api.network.Network;
import de.drhadrian.oNetwork.api.server.ServerStatus;
import de.drhadrian.oNetwork.api.service.Services;
import de.drhadrian.oNetwork.api.storage.StorageService;
import de.drhadrian.oNetwork.api.text.Texts;
import de.drhadrian.oNetwork.api.transfer.TransferService;
import org.slf4j.Logger;

import java.nio.file.Path;
import java.time.Duration;
import java.util.Optional;

/**
 * The only way a module reaches anything. Everything registered here belongs to the module and is
 * removed by the core when the module is disabled, fails or is reloaded.
 */
public interface ModuleContext {

    ModuleInfo info();

    /** The proxy, for reading players and servers. Register listeners, commands and tasks through this context only. */
    ProxyServer proxy();

    /** Logger named after the module ("oNetwork/join"). English, plain text. */
    Logger logger();

    /** The module's {@code modules/<id>/config.yml}, loaded (and completed with new defaults) before {@link Module#enable}. */
    ModuleConfig config();

    /** {@code plugins/onetwork/modules/<id>/}: the module's own folder. */
    Path dataDirectory();

    /**
     * Subscribes {@code handler} to {@code event}. Handlers on the login path must return quickly:
     * no I/O, no waiting.
     *
     * @param priority higher runs earlier (Velocity's order); 0 is normal
     */
    <E> void listen(Class<E> event, short priority, EventHandler<E> handler);

    /** Runs {@code task} once after {@code delay} on Velocity's scheduler. */
    TaskHandle runLater(Duration delay, Runnable task);

    /** Runs {@code task} every {@code period}, first after {@code delay}. */
    TaskHandle repeat(Duration delay, Duration period, Runnable task);

    /**
     * Adds {@code /network <id> …}. The builder must be the literal named exactly like the module's id;
     * it appears and disappears with the module.
     */
    void command(LiteralArgumentBuilder<CommandSource> subtree);

    /** Typed services between modules. */
    Services services();

    /** Which backend servers are reachable (pinged in the background, never on the login path). */
    ServerStatus servers();

    /** Groups, versions and server states. */
    Network network();

    /** Moving players; transfers started here are cancelled when the module stops. */
    TransferService transfers();

    /** Messages: rendering for a viewer's language, sending, formatting values. */
    Texts texts();

    /** The shared storage; none in oNetwork 1.0.0 (no module keeps data yet), so always empty for now. */
    Optional<StorageService> storage();

    /** {@code production}, {@code staging} or empty: from {@code -Donet.env} or {@code ONET_ENV}. Changes nothing by itself. */
    String environment();
}
