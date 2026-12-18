package de.drhadrian.oNetwork.core;

import de.drhadrian.oNetwork.api.config.ModuleConfig;
import de.drhadrian.oNetwork.api.module.Module;
import de.drhadrian.oNetwork.api.module.ModuleInfo;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;

/**
 * The modules and their lifecycle. Modules start in dependency order and stop in reverse; a module
 * whose dependency is missing, off or failed stays off and says why; one that throws in
 * {@code enable} is rolled back and marked failed while the others keep running. All lifecycle
 * changes are serialized (one at a time); reading the states is safe from any thread.
 */
public final class ModuleRegistry {

    /** Creates a fresh context (with the module's freshly loaded config) for one enable. */
    @FunctionalInterface
    public interface ContextFactory {
        ModuleContextImpl create(Module module) throws Exception;
    }

    public enum State { ENABLED, DISABLED, FAILED, WAITING }

    /** A module's state; {@code reason} explains FAILED and WAITING. */
    public record Status(ModuleInfo info, State state, @Nullable String reason, List<String> dependents) {
    }

    public enum Kind {
        /** Done as asked. */
        DONE,
        /** Nothing to do (already in that state). */
        ALREADY,
        /** No module with that id. */
        UNKNOWN,
        /** Needs modules that aren't enabled ({@code modules}). */
        NEEDS,
        /** Enabled modules need it ({@code modules}). */
        NEEDED_BY,
        /** It threw while starting; rolled back ({@code reason}). */
        FAILED,
        /** It is part of a dependency cycle and can never start ({@code reason}). */
        CYCLE
    }

    /** The result of a runtime command. */
    public record Outcome(Kind kind, List<String> modules, @Nullable String reason) {
        static Outcome of(final Kind kind) {
            return new Outcome(kind, List.of(), null);
        }
    }

    private static final class Entry {
        final Module module;
        final ModuleInfo info;
        volatile State state = State.DISABLED;
        volatile @Nullable String reason;
        @Nullable ModuleContextImpl context;

        Entry(final Module module) {
            this.module = module;
            this.info = module.info();
        }
    }

    private final Map<String, Entry> entries = new LinkedHashMap<>();
    /** Dependency order (dependencies first); modules in a cycle are not in it. */
    private final List<String> order;
    private final Map<String, String> cycles = new LinkedHashMap<>();
    private final ContextFactory factory;
    private final Logger logger;

    public ModuleRegistry(final List<Module> modules, final ContextFactory factory, final Logger logger) {
        this.factory = factory;
        this.logger = logger;
        for (final Module module : modules) {
            final Entry entry = new Entry(module);
            if (this.entries.putIfAbsent(entry.info.id(), entry) != null) {
                throw new IllegalArgumentException("two modules have the id " + entry.info.id());
            }
        }
        this.order = List.copyOf(this.sort());
        for (final Map.Entry<String, String> cycle : this.cycles.entrySet()) {
            final Entry entry = this.entries.get(cycle.getKey());
            entry.state = State.FAILED;
            entry.reason = cycle.getValue();
            this.logger.error("Module {} can't start: {}", cycle.getKey(), cycle.getValue());
        }
    }

    /** Depth-first topological sort; records every module that is part of a cycle. */
    private List<String> sort() {
        final List<String> sorted = new ArrayList<>();
        final Set<String> done = new HashSet<>();
        for (final String id : this.entries.keySet()) {
            this.visit(id, new ArrayList<>(), done, sorted);
        }
        sorted.removeAll(this.cycles.keySet());
        return sorted;
    }

    private void visit(final String id, final List<String> path, final Set<String> done, final List<String> sorted) {
        if (done.contains(id)) {
            return;
        }
        final int at = path.indexOf(id);
        if (at >= 0) {
            final List<String> loop = new ArrayList<>(path.subList(at, path.size()));
            loop.add(id);
            final String description = "dependency cycle: " + String.join(" → ", loop);
            for (final String member : loop) {
                this.cycles.putIfAbsent(member, description);
            }
            return;
        }
        final Entry entry = this.entries.get(id);
        if (entry == null) {
            return; // a missing dependency: its dependents wait
        }
        path.add(id);
        for (final String dependency : entry.info.dependencies()) {
            this.visit(dependency, path, done, sorted);
        }
        path.removeLast();
        done.add(id);
        sorted.add(id);
    }

    /** Starts every module {@code wanted} accepts, in dependency order (startup and after a reload). */
    public synchronized void start(final Predicate<String> wanted) {
        for (final String id : this.order) {
            final Entry entry = this.entries.get(id);
            if (wanted.test(id) && entry.state != State.ENABLED) {
                this.startIfReady(entry);
            }
        }
    }

    /** Enables the module if all its dependencies are enabled, otherwise marks it waiting. */
    private void startIfReady(final Entry entry) {
        final List<String> missing = this.missingDependencies(entry);
        if (missing.isEmpty()) {
            this.doEnable(entry);
        } else {
            entry.state = State.WAITING;
            entry.reason = this.describeMissing(missing);
            this.logger.warn("Module {} stays off: {}", entry.info.id(), entry.reason);
        }
    }

    private List<String> missingDependencies(final Entry entry) {
        final List<String> missing = new ArrayList<>();
        for (final String dependency : entry.info.dependencies()) {
            final Entry needed = this.entries.get(dependency);
            if (needed == null || needed.state != State.ENABLED) {
                missing.add(dependency);
            }
        }
        return missing;
    }

    private String describeMissing(final List<String> missing) {
        final List<String> parts = new ArrayList<>();
        for (final String dependency : missing) {
            final Entry needed = this.entries.get(dependency);
            parts.add(needed == null ? dependency + " (not part of this oNetwork version)"
                : dependency + " (" + needed.state.name().toLowerCase(java.util.Locale.ROOT) + ")");
        }
        return "needs " + String.join(", ", parts);
    }

    /** Turns a module on (staff command). Modules that were waiting for it start too. */
    public synchronized Outcome enable(final String id) {
        final Entry entry = this.entries.get(id);
        if (entry == null) {
            return Outcome.of(Kind.UNKNOWN);
        }
        if (this.cycles.containsKey(id)) {
            return new Outcome(Kind.CYCLE, List.of(), this.cycles.get(id));
        }
        if (entry.state == State.ENABLED) {
            return Outcome.of(Kind.ALREADY);
        }
        final List<String> missing = this.missingDependencies(entry);
        if (!missing.isEmpty()) {
            entry.state = State.WAITING;
            entry.reason = this.describeMissing(missing);
            return new Outcome(Kind.NEEDS, List.copyOf(missing), entry.reason);
        }
        if (!this.doEnable(entry)) {
            return new Outcome(Kind.FAILED, List.of(), entry.reason);
        }
        this.startWaiting();
        return Outcome.of(Kind.DONE);
    }

    /** Starts modules that were waiting and whose dependencies are all enabled now. */
    private void startWaiting() {
        for (final String id : this.order) {
            final Entry entry = this.entries.get(id);
            if (entry.state == State.WAITING && this.missingDependencies(entry).isEmpty()) {
                this.doEnable(entry);
            }
        }
    }

    /** Turns a module off (staff command); refused while enabled modules depend on it. */
    public synchronized Outcome disable(final String id) {
        final Entry entry = this.entries.get(id);
        if (entry == null) {
            return Outcome.of(Kind.UNKNOWN);
        }
        if (entry.state == State.WAITING || (entry.state == State.FAILED && !this.cycles.containsKey(id))) {
            entry.state = State.DISABLED;
            entry.reason = null;
            return Outcome.of(Kind.DONE);
        }
        if (entry.state != State.ENABLED) {
            return Outcome.of(Kind.ALREADY);
        }
        final List<String> dependents = this.enabledDependents(id);
        if (!dependents.isEmpty()) {
            return new Outcome(Kind.NEEDED_BY, dependents, null);
        }
        this.doDisable(entry);
        return Outcome.of(Kind.DONE);
    }

    /**
     * Reloads a module (its config is read again): modules that depend on it are stopped first and
     * started again afterwards.
     */
    public synchronized Outcome reload(final String id) {
        final Entry entry = this.entries.get(id);
        if (entry == null) {
            return Outcome.of(Kind.UNKNOWN);
        }
        if (entry.state != State.ENABLED) {
            return Outcome.of(Kind.ALREADY);
        }
        final List<String> dependents = this.transitiveEnabledDependents(id);
        for (int i = dependents.size() - 1; i >= 0; i--) {
            this.doDisable(this.entries.get(dependents.get(i)));
        }
        this.doDisable(entry);
        final boolean ok = this.doEnable(entry);
        for (final String dependent : dependents) {
            this.startIfReady(this.entries.get(dependent));
        }
        return ok ? Outcome.of(Kind.DONE) : new Outcome(Kind.FAILED, List.of(), entry.reason);
    }

    /** Stops every enabled module in reverse dependency order; each on its own (shutdown, full reload). */
    public synchronized void stopAll() {
        for (int i = this.order.size() - 1; i >= 0; i--) {
            final Entry entry = this.entries.get(this.order.get(i));
            if (entry.state == State.ENABLED) {
                this.doDisable(entry);
            } else if (!this.cycles.containsKey(entry.info.id())) {
                entry.state = State.DISABLED;
                entry.reason = null;
            }
        }
    }

    /** Full reload: everything stops, then the wanted modules start again with fresh configs. */
    public synchronized void restart(final Predicate<String> wanted) {
        this.stopAll();
        this.start(wanted);
    }

    private boolean doEnable(final Entry entry) {
        final ModuleContextImpl context;
        try {
            context = this.factory.create(entry.module);
        } catch (final Exception | LinkageError e) {
            entry.state = State.FAILED;
            entry.reason = "its setup failed: " + e;
            this.logger.error("Module {} failed to start: its setup failed", entry.info.id(), e);
            return false;
        }
        try {
            entry.module.enable(context);
            entry.context = context;
            entry.state = State.ENABLED;
            entry.reason = null;
            this.logger.info("Module {} {} enabled.", entry.info.id(), entry.info.version());
            return true;
        } catch (final Exception | LinkageError e) {
            final int leftovers = context.close();
            entry.context = null;
            entry.state = State.FAILED;
            entry.reason = e.toString();
            this.logger.error("Module {} failed to start; everything it registered was removed{}", entry.info.id(),
                leftovers == 0 ? "" : " (" + leftovers + " removals failed)", e);
            return false;
        }
    }

    private void doDisable(final Entry entry) {
        final ModuleContextImpl context = entry.context;
        try {
            if (context != null) {
                entry.module.disable(context);
            }
        } catch (final Exception | LinkageError e) {
            this.logger.error("Module {} threw while stopping; its registrations are removed anyway", entry.info.id(), e);
        } finally {
            if (context != null) {
                context.close();
            }
            entry.context = null;
            entry.state = State.DISABLED;
            entry.reason = null;
            this.logger.info("Module {} disabled.", entry.info.id());
        }
    }

    /** Enabled modules that declare {@code id} as a dependency (directly). */
    private List<String> enabledDependents(final String id) {
        final List<String> result = new ArrayList<>();
        for (final String other : this.order) {
            final Entry entry = this.entries.get(other);
            if (entry.state == State.ENABLED && entry.info.dependencies().contains(id)) {
                result.add(other);
            }
        }
        return result;
    }

    /** Enabled modules that need {@code id} directly or through others, in dependency order. */
    private List<String> transitiveEnabledDependents(final String id) {
        final Set<String> needing = new HashSet<>(Set.of(id));
        final List<String> result = new ArrayList<>();
        for (final String other : this.order) {
            final Entry entry = this.entries.get(other);
            if (!other.equals(id) && entry.state == State.ENABLED && entry.info.dependencies().stream().anyMatch(needing::contains)) {
                needing.add(other);
                result.add(other);
            }
        }
        return result;
    }

    /** Every module's state, in dependency order (modules in a cycle last). */
    public List<Status> statuses() {
        final List<String> ids = new ArrayList<>(this.order);
        ids.addAll(this.cycles.keySet());
        final List<Status> result = new ArrayList<>(ids.size());
        for (final String id : ids) {
            final Entry entry = this.entries.get(id);
            final List<String> dependents = new ArrayList<>();
            for (final Entry other : this.entries.values()) {
                if (other.info.dependencies().contains(id)) {
                    dependents.add(other.info.id());
                }
            }
            result.add(new Status(entry.info, entry.state, entry.reason, List.copyOf(dependents)));
        }
        return result;
    }

    public Optional<Status> status(final String id) {
        return this.statuses().stream().filter(status -> status.info().id().equals(id)).findFirst();
    }

    /** The module with this id, if installed. */
    public Optional<Module> module(final String id) {
        final Entry entry = this.entries.get(id);
        return entry == null ? Optional.empty() : Optional.of(entry.module);
    }

    /** Ids of all installed modules, in dependency order. */
    public List<String> ids() {
        final List<String> ids = new ArrayList<>(this.order);
        ids.addAll(this.cycles.keySet());
        return List.copyOf(ids);
    }

    /** The config of an enabled module, as loaded for its current enable. */
    public synchronized Optional<ModuleConfig> config(final String id) {
        final Entry entry = this.entries.get(id);
        return entry == null || entry.context == null ? Optional.empty() : Optional.of(entry.context.config());
    }

    /** The context of an enabled module (tests). */
    synchronized Optional<ModuleContextImpl> context(final String id) {
        final Entry entry = this.entries.get(id);
        return entry == null || entry.context == null ? Optional.empty() : Optional.of(entry.context);
    }
}
