package de.drhadrian.oNetwork.module.fallback;

import de.drhadrian.oNetwork.api.network.ServerSnapshot;
import de.drhadrian.oNetwork.api.network.ServerState;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Picks the next fallback server from a chain of groups or servers: of each entry, in order, the emptiest
 * server that the player hasn't been tried on during this move, that is online (or not known yet), takes
 * the player's version and that no gate refuses. Pure logic, tested on its own.
 */
public final class FallbackRouter {

    /** What the router may ask. */
    public interface Probe {
        /** The servers a chain entry (group or server) stands for; empty when unknown. */
        List<String> servers(String entry);

        ServerSnapshot state(String server);

        /** The player's version is taken there. */
        boolean accepts(String server);

        /** No gate refuses the player there. */
        boolean allowed(String server);
    }

    private FallbackRouter() {
    }

    public static Optional<String> next(final List<String> chain, final Set<String> tried, final Probe probe) {
        for (final String entry : chain) {
            final List<String> servers = new ArrayList<>(probe.servers(entry));
            servers.sort(Comparator.comparingInt(server -> probe.state(server).online()));
            for (final String server : servers) {
                if (tried.contains(server)) {
                    continue;
                }
                final ServerState state = probe.state(server).state();
                if (state != ServerState.ONLINE && state != ServerState.UNKNOWN) {
                    continue;
                }
                if (probe.accepts(server) && probe.allowed(server)) {
                    return Optional.of(server);
                }
            }
        }
        return Optional.empty();
    }

    /** The first chain entry that has a usable server (the target of an early move), with the entries after it. */
    public static Optional<List<String>> firstUsable(final List<String> chain, final Set<String> excluded, final Probe probe) {
        for (int i = 0; i < chain.size(); i++) {
            for (final String server : probe.servers(chain.get(i))) {
                if (!excluded.contains(server) && probe.state(server).state() == ServerState.ONLINE) {
                    return Optional.of(chain.subList(i, chain.size()));
                }
            }
        }
        return Optional.empty();
    }
}
