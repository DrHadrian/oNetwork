package de.drhadrian.oNetwork.api.network;

import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * Groups, versions and server states: what every module uses instead of server names. Safe from any
 * thread. Listeners and sources registered through a module's context are removed when the module stops.
 */
public interface Network {

    List<GroupInfo> groups();

    Optional<GroupInfo> group(String name);

    /** The group a server belongs to, if any. */
    Optional<GroupInfo> groupOf(String server);

    /**
     * The servers a name stands for: a group's servers (in config order), or the server itself when Velocity
     * knows it. Empty for unknown names.
     */
    List<String> resolve(String serverOrGroup);

    /** The name players see: the group's display name, or the server's own name if it is in no group. */
    String displayName(String serverOrGroup);

    /** Whether a player with {@code protocol} may be sent to {@code server} (its group's versions). */
    boolean accepts(String server, int protocol);

    /** The versions a server needs, for the refusal screen ("26.3", "26.1-26.3"). */
    String versionsText(String server);

    ServerSnapshot state(String server);

    GroupSnapshot groupState(String group);

    /** Every known server's state, sorted by name. */
    List<ServerSnapshot> states();

    /** Called on every state change (on the thread that caused it; must be fast). */
    void onStateChange(Consumer<StateChange> listener);

    /** Called for every kick the fallback module classified. */
    void onKick(Consumer<KickEvent> listener);

    /** Publishes a classified kick (the fallback module), also as an incident for the state rules. */
    void reportKick(KickEvent kick);

    /** Registers a state source (maintenance); higher priority wins over lower. */
    StateSource registerStateSource(String name, int priority);

    /** Adds a MOTD line provider. */
    void addMotdProvider(MotdProvider provider);
}
