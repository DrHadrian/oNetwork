package de.drhadrian.oNetwork.module.join;

import de.drhadrian.oNetwork.api.network.ServerSnapshot;
import de.drhadrian.oNetwork.api.network.ServerState;
import de.drhadrian.oNetwork.api.transfer.GateDecision;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Picks the first server for a joining player. Pure logic: it only reads what it is given, so the
 * event handler stays fast and every rule is tested on its own.
 *
 * <ol>
 *   <li>The player's forced host (the address they connected with), if it has targets.</li>
 *   <li>The targets in order.</li>
 *   <li>The last resort, unless it is known to be down.</li>
 *   <li>Nothing: Velocity's own choice stays (its try list), so nobody is ever locked out. Only when every
 *       server that was looked at was skipped because of the player's version does the player get a
 *       screen naming the versions the network takes.</li>
 * </ol>
 * A target is a group or a server. A server of it can be used when the player has the target's permission
 * (if it has one), its state is {@code ONLINE} (or not known yet), it isn't full, it takes the player's
 * version and every gate allows it. Of a group's usable servers the emptiest wins.
 */
public final class JoinRouter {

    /** Where the choice came from. */
    public enum Source { FORCED_HOST, TARGET, LAST_RESORT, NONE, VERSION }

    /**
     * @param server   the chosen Velocity server, or null to keep Velocity's choice
     * @param versions for {@link Source#VERSION}: the versions the skipped servers need
     */
    public record Decision(@Nullable String server, Source source, @Nullable String versions) {
    }

    /** What the router may ask about the player and the network. */
    public interface Probe {
        /** The servers a target (group or server) stands for; empty when unknown. */
        List<String> servers(String target);

        boolean permitted(String permission);

        ServerSnapshot state(String server);

        /** Whether the server takes the player's version. */
        boolean accepts(String server);

        /** The versions a server needs, for the refusal screen. */
        String versions(String server);

        GateDecision gate(String server);
    }

    private JoinRouter() {
    }

    /** Why servers were skipped, to tell a version refusal apart. */
    private static final class Skips {
        int looked;
        int version;
        final List<String> needed = new ArrayList<>();
    }

    public static Decision choose(final JoinSettings settings, final @Nullable String host, final Probe probe) {
        final Skips skips = new Skips();
        if (host != null) {
            final List<JoinSettings.Target> forced = settings.forcedHosts().get(host);
            if (forced != null) {
                for (final JoinSettings.Target target : forced) {
                    final String server = pick(target, probe, skips);
                    if (server != null) {
                        return new Decision(server, Source.FORCED_HOST, null);
                    }
                }
            }
        }
        for (final JoinSettings.Target target : settings.targets()) {
            final String server = pick(target, probe, skips);
            if (server != null) {
                return new Decision(server, Source.TARGET, null);
            }
        }
        final String lastResort = settings.lastResort();
        if (!lastResort.isEmpty()) {
            for (final String server : probe.servers(lastResort)) {
                final ServerState state = probe.state(server).state();
                if (state == ServerState.OFFLINE || state == ServerState.CRASHED) {
                    continue;
                }
                skips.looked++;
                if (!probe.accepts(server)) {
                    skips.version++;
                    addNeeded(skips, probe.versions(server));
                    continue;
                }
                return new Decision(server, Source.LAST_RESORT, null);
            }
        }
        if (skips.looked > 0 && skips.version == skips.looked && !skips.needed.isEmpty()) {
            return new Decision(null, Source.VERSION, String.join(", ", skips.needed));
        }
        return new Decision(null, Source.NONE, null);
    }

    /** The emptiest usable server of a target, or null. */
    static @Nullable String pick(final JoinSettings.Target target, final Probe probe, final Skips skips) {
        if (!target.permission().isEmpty() && !probe.permitted(target.permission())) {
            return null;
        }
        final List<String> servers = new ArrayList<>(probe.servers(target.target()));
        servers.sort(Comparator.comparingInt(server -> probe.state(server).online()));
        for (final String server : servers) {
            final ServerSnapshot snapshot = probe.state(server);
            if (!target.whenUnavailable()) {
                if (snapshot.state() != ServerState.ONLINE && snapshot.state() != ServerState.UNKNOWN) {
                    continue;
                }
                if (snapshot.full()) {
                    continue;
                }
            }
            skips.looked++;
            if (!probe.accepts(server)) {
                skips.version++;
                addNeeded(skips, probe.versions(server));
                continue;
            }
            final GateDecision decision = probe.gate(server);
            if (decision instanceof GateDecision.Allow) {
                return server;
            }
            if (decision instanceof final GateDecision.Redirect redirect) {
                for (final String other : probe.servers(redirect.target())) {
                    final ServerState state = probe.state(other).state();
                    if ((state == ServerState.ONLINE || state == ServerState.UNKNOWN) && probe.accepts(other)) {
                        return other;
                    }
                }
            }
        }
        return null;
    }

    private static void addNeeded(final Skips skips, final String versions) {
        if (!versions.isEmpty() && !skips.needed.contains(versions)) {
            skips.needed.add(versions);
        }
    }
}
