package de.drhadrian.oNetwork;

import com.mojang.brigadier.tree.LiteralCommandNode;
import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.proxy.ProxyServer;
import de.drhadrian.oNetwork.api.module.Module;
import de.drhadrian.oNetwork.module.fallback.FallbackModule;
import de.drhadrian.oNetwork.module.join.JoinModule;
import de.drhadrian.oNetwork.testing.TestCore;

import java.nio.file.Path;
import java.util.List;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** The plugin's built-in modules, enabled on a test core, for the standard tests. */
final class Modules {

    private Modules() {
    }

    /** Fresh instances of every built-in module (the same list the plugin starts). */
    static List<Module> all() {
        return List.of(new JoinModule(), new FallbackModule());
    }

    /** Every module enabled with its bundled config; returns their command subtrees. */
    static List<LiteralCommandNode<CommandSource>> enabledSubtrees(final Path folder) throws Exception {
        final ProxyServer proxy = mock(ProxyServer.class);
        when(proxy.getAllPlayers()).thenReturn(List.of());
        final TestCore core = new TestCore(proxy);
        for (final Module module : all()) {
            module.enable(core.context(module, TestCore.bundledConfig(module), folder));
        }
        return core.commands.subtrees();
    }
}
