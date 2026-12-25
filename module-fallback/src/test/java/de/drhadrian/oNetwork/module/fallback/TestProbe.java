package de.drhadrian.oNetwork.module.fallback;

import de.drhadrian.oNetwork.api.network.PlayerCause;
import de.drhadrian.oNetwork.api.network.ServerSnapshot;
import de.drhadrian.oNetwork.api.network.ServerState;

import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** A {@link FallbackRouter.Probe} from plain maps: groups, states, servers for another version, refusing gates. */
final class TestProbe implements FallbackRouter.Probe {

    final Map<String, List<String>> groups = new HashMap<>();
    final Map<String, ServerState> states = new HashMap<>();
    final Map<String, Integer> online = new HashMap<>();
    final Set<String> registered = new HashSet<>();
    final Set<String> wrongVersion = new HashSet<>();
    final Set<String> denied = new HashSet<>();

    TestProbe(final String... servers) {
        this.registered.addAll(List.of(servers));
    }

    TestProbe state(final String server, final ServerState state) {
        this.states.put(server, state);
        return this;
    }

    @Override
    public List<String> servers(final String entry) {
        if (this.groups.containsKey(entry)) {
            return this.groups.get(entry);
        }
        return this.registered.contains(entry) ? List.of(entry) : List.of();
    }

    @Override
    public ServerSnapshot state(final String server) {
        return new ServerSnapshot(server, this.states.getOrDefault(server, ServerState.UNKNOWN), null, null, PlayerCause.NONE,
            this.online.getOrDefault(server, 0), 100, -1, null, Instant.now(), "test");
    }

    @Override
    public boolean accepts(final String server) {
        return !this.wrongVersion.contains(server);
    }

    @Override
    public boolean allowed(final String server) {
        return !this.denied.contains(server);
    }
}
