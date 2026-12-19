package de.drhadrian.onetwork.itest;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.plugin.messaging.PluginMessageListener;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A test-only stand-in for oNetworkBridge in the integration test (never shipped). It writes every
 * message it receives on onetwork:bridge to bridge-received.log, says hello and subscribes to states
 * when a player joins, and answers a restart-request with a real countdown that ends in a shutdown
 * (with restart.flag, so the test script starts the server again).
 */
public final class TestBridge extends JavaPlugin implements Listener, PluginMessageListener {

    private static final String CHANNEL = "onetwork:bridge";
    private static final Pattern ID = Pattern.compile("\"id\":\"([A-Za-z0-9-]{1,36})\"");
    private static final Pattern SECONDS = Pattern.compile("\"seconds\":(\\d+)");

    @Override
    public void onEnable() {
        getServer().getMessenger().registerOutgoingPluginChannel(this, CHANNEL);
        getServer().getMessenger().registerIncomingPluginChannel(this, CHANNEL, this);
        getServer().getPluginManager().registerEvents(this, this);
    }

    @Override
    public void onDisable() {
        send("{\"v\":1,\"type\":\"stopping\"}");
    }

    @EventHandler
    public void onJoin(final PlayerJoinEvent event) {
        Bukkit.getScheduler().runTaskLater(this, () -> {
            send("{\"v\":1,\"type\":\"hello\",\"bridge\":\"itest\",\"server\":\"m4u\"}");
            send("{\"v\":1,\"type\":\"subscribe-states\"}");
        }, 20L);
    }

    @Override
    public void onPluginMessageReceived(final String channel, final Player player, final byte[] message) {
        final String text = new String(message, StandardCharsets.UTF_8);
        try {
            Files.writeString(Path.of("bridge-received.log"), text + "\n", StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (final IOException e) {
            getLogger().warning("Could not write bridge-received.log: " + e);
        }
        if (text.contains("\"type\":\"restart-request\"")) {
            final Matcher id = ID.matcher(text);
            final Matcher seconds = SECONDS.matcher(text);
            if (id.find() && seconds.find()) {
                countdown(id.group(1), Integer.parseInt(seconds.group(1)));
            }
        }
    }

    private void countdown(final String id, final int seconds) {
        getLogger().info("Countdown " + id + ": " + seconds + " s");
        send("{\"v\":1,\"type\":\"restart-scheduled\",\"id\":\"" + id + "\",\"seconds\":" + seconds + "}");
        Bukkit.getScheduler().runTaskLater(this, () -> {
            send("{\"v\":1,\"type\":\"countdown-ended\",\"id\":\"" + id + "\"}");
            try {
                Files.writeString(Path.of("restart.flag"), id);
            } catch (final IOException e) {
                getLogger().warning("Could not write restart.flag: " + e);
            }
            Bukkit.getScheduler().runTaskLater(this, Bukkit::shutdown, 10L);
        }, seconds * 20L);
    }

    /** Sends through any player on this server (plugin messages need one). */
    private void send(final String json) {
        for (final Player player : Bukkit.getOnlinePlayers()) {
            player.sendPluginMessage(this, CHANNEL, json.getBytes(StandardCharsets.UTF_8));
            return;
        }
    }
}
