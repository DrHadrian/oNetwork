package de.drhadrian.oNetwork.api.module;

import de.drhadrian.oNetwork.api.health.HealthCheck;

import java.util.List;
import java.util.Set;

/**
 * A part of oNetwork that can be turned on, off and reloaded while the proxy runs.
 *
 * <p>Everything a module registers goes through its {@link ModuleContext} (listeners, commands,
 * tasks, services, watched servers). The core tracks it and removes all of it when the module is
 * disabled or fails, even if {@link #disable} throws. A reload is a disable followed by an enable,
 * done by the core, so nothing can ever be registered twice.
 *
 * <p>The module's default config is the resource {@code onetwork/modules/<id>/config.yml} in the jar;
 * its messages are the lang keys {@code onetwork.<id>.*}.
 */
public interface Module {

    /** Id, name, version and dependencies; must not change while the proxy runs. */
    ModuleInfo info();

    /**
     * Starts the module. Throwing rolls everything registered so far back; the module is then
     * marked failed and the rest of the network keeps running.
     */
    void enable(ModuleContext context) throws Exception;

    /** Stops the module: release what {@link #enable} built that the core doesn't track (own state). */
    void disable(ModuleContext context);

    /**
     * Dotted paths of config sections whose entries the admin names (server lists, display names).
     * Updates add missing settings to the module's config file but never add entries to these sections.
     */
    default Set<String> freeFormConfigSections() {
        return Set.of();
    }

    /** Checks shown under the module's name in {@code /network status}; they run only while it is enabled. */
    default List<HealthCheck> healthChecks() {
        return List.of();
    }
}
