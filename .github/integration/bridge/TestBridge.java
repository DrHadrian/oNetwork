package de.drhadrian.onetwork.itest;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.plugin.messaging.PluginMessageListener;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.HashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A test-only stand-in for oNetworkBridge (protocol v2) in the integration test, never shipped. It writes
 * every message it receives to bridge-received.log, says hello and subscribes to states when a player
 * joins, checks signed requests like PROTOCOL.md §5 (server, ts, signature, replay) and runs the countdown;
 * at zero it only sends countdown-ended: the proxy's (fake) Pelican restarts or stops the server.
 */
public final class TestBridge extends JavaPlugin implements Listener, PluginMessageListener {

    private static final String CHANNEL = "onetwork:bridge";
    private static final String SERVER_NAME = "m4u";

    private final Set<String> seen = new HashSet<>();
    private String secret;
    private int task = -1;

    @Override
    public void onEnable() {
        final String env = System.getenv("ONETWORK_BRIDGE_SECRET");
        this.secret = env == null ? null : env.strip();
        getServer().getMessenger().registerOutgoingPluginChannel(this, CHANNEL);
        getServer().getMessenger().registerIncomingPluginChannel(this, CHANNEL, this);
        getServer().getPluginManager().registerEvents(this, this);
    }

    @Override
    public void onDisable() {
        send("{\"v\":2,\"type\":\"stopping\"}");
    }

    @EventHandler
    public void onJoin(final PlayerJoinEvent event) {
        Bukkit.getScheduler().runTaskLater(this, () -> {
            send("{\"v\":2,\"type\":\"hello\",\"bridge\":\"itest\",\"server\":\"" + SERVER_NAME + "\",\"requests\":" + (this.secret != null) + "}");
            send("{\"v\":2,\"type\":\"subscribe-states\"}");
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
        final String type = field(text, "type");
        if (!"countdown-request".equals(type) && !"cancel-request".equals(type)) {
            return;
        }
        final String id = field(text, "id");
        final String why = this.check(text, type);
        if (why != null) {
            getLogger().info("Rejected " + type + " " + id + ": " + why);
            send("{\"v\":2,\"type\":\"request-rejected\",\"id\":\"" + (id == null ? "" : id) + "\",\"why\":\"" + why + "\"}");
            return;
        }
        if ("countdown-request".equals(type)) {
            countdown(id, field(text, "action"), Integer.parseInt(number(text, "seconds")));
        } else if (this.task >= 0) {
            Bukkit.getScheduler().cancelTask(this.task);
            this.task = -1;
            send("{\"v\":2,\"type\":\"countdown-cancelled\",\"id\":\"" + field(text, "countdown") + "\"}");
        } else {
            send("{\"v\":2,\"type\":\"request-rejected\",\"id\":\"" + id + "\",\"why\":\"unknown-countdown\"}");
        }
    }

    /** PROTOCOL.md §5, checks 1, 3, 4, 5, 6 (the test proxy never sends invalid fields). */
    private String check(final String text, final String type) {
        if (this.secret == null) {
            return "disabled";
        }
        if (!SERVER_NAME.equals(field(text, "server"))) {
            return "server";
        }
        final long ts = Long.parseLong(number(text, "ts"));
        if (Math.abs(System.currentTimeMillis() / 1000 - ts) > 30) {
            return "expired";
        }
        final String reason = field(text, "reason");
        final String canonical = String.join("\n", "onetwork-bridge", "2", type, field(text, "server"), field(text, "id"),
            "cancel-request".equals(type) ? field(text, "countdown") : "", "countdown-request".equals(type) ? field(text, "action") : "",
            "countdown-request".equals(type) ? number(text, "seconds") : "", reason == null ? "" : reason, Long.toString(ts));
        try {
            final Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(this.secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            final String expected = Base64.getUrlEncoder().withoutPadding().encodeToString(mac.doFinal(canonical.getBytes(StandardCharsets.UTF_8)));
            if (!MessageDigest.isEqual(expected.getBytes(StandardCharsets.US_ASCII), field(text, "sig").getBytes(StandardCharsets.US_ASCII))) {
                return "signature";
            }
        } catch (final Exception e) {
            return "signature";
        }
        return this.seen.add(field(text, "id")) ? null : "replay";
    }

    private void countdown(final String id, final String action, final int seconds) {
        getLogger().info("Countdown " + id + " (" + action + "): " + seconds + " s");
        send("{\"v\":2,\"type\":\"countdown-scheduled\",\"id\":\"" + id + "\",\"action\":\"" + action + "\",\"seconds\":" + seconds + "}");
        if (this.task >= 0) {
            Bukkit.getScheduler().cancelTask(this.task);
        }
        this.task = Bukkit.getScheduler().runTaskLater(this, () -> {
            this.task = -1;
            send("{\"v\":2,\"type\":\"countdown-ended\",\"id\":\"" + id + "\"}");
            getLogger().info("Countdown " + id + " ended; waiting for Pelican");
        }, seconds * 20L).getTaskId();
    }

    private static String field(final String json, final String name) {
        final Matcher matcher = Pattern.compile("\"" + name + "\":\"((?:[^\"\\\\]|\\\\.)*)\"").matcher(json);
        return matcher.find() ? matcher.group(1) : null;
    }

    private static String number(final String json, final String name) {
        final Matcher matcher = Pattern.compile("\"" + name + "\":(\\d+)").matcher(json);
        return matcher.find() ? matcher.group(1) : null;
    }

    /** Sends through any player on this server (plugin messages need one). */
    private void send(final String json) {
        for (final Player player : Bukkit.getOnlinePlayers()) {
            player.sendPluginMessage(this, CHANNEL, json.getBytes(StandardCharsets.UTF_8));
            return;
        }
    }
}
