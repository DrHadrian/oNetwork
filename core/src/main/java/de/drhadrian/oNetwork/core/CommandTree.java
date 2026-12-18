package de.drhadrian.oNetwork.core;

import com.mojang.brigadier.tree.LiteralCommandNode;
import com.velocitypowered.api.command.CommandSource;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The module subtrees of {@code /network}. A change calls the listener, which registers the root
 * command again (Velocity has no way to add a child to a registered command).
 */
public final class CommandTree {

    private final Map<String, LiteralCommandNode<CommandSource>> modules = new ConcurrentHashMap<>();
    private volatile Runnable changed = () -> { };

    /** What to do when a subtree is added or removed (rebuild the root command). */
    public void onChange(final Runnable listener) {
        this.changed = listener;
    }

    public void add(final String module, final LiteralCommandNode<CommandSource> subtree) {
        this.modules.put(module, subtree);
        this.changed.run();
    }

    public void remove(final String module) {
        if (this.modules.remove(module) != null) {
            this.changed.run();
        }
    }

    /** The current subtrees, ordered by module id. */
    public List<LiteralCommandNode<CommandSource>> subtrees() {
        final List<String> ids = new ArrayList<>(this.modules.keySet());
        ids.sort(null);
        final List<LiteralCommandNode<CommandSource>> result = new ArrayList<>();
        for (final String id : ids) {
            final LiteralCommandNode<CommandSource> node = this.modules.get(id);
            if (node != null) {
                result.add(node);
            }
        }
        return result;
    }
}
