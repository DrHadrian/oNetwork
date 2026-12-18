package de.drhadrian.oNetwork.core;

import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.velocitypowered.api.command.BrigadierCommand;
import de.drhadrian.oNetwork.api.module.Module;
import de.drhadrian.oNetwork.api.module.ModuleContext;
import de.drhadrian.oNetwork.api.module.ModuleInfo;
import de.drhadrian.oNetwork.testing.TestCore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The module system: order, cycles, dependencies, rollback, runtime control, cleanup. */
class ModuleRegistryTest {

    @TempDir
    Path folder;

    private TestCore core;
    private final List<String> log = new CopyOnWriteArrayList<>();

    @BeforeEach
    void setUp() {
        this.core = new TestCore(null);
    }

    private ModuleRegistry registry(final Module... modules) {
        return new ModuleRegistry(List.of(modules), module -> this.core.context(module, "config-version: 1", this.folder),
            LoggerFactory.getLogger("test"));
    }

    private ModuleRegistry.State state(final ModuleRegistry registry, final String id) {
        return registry.status(id).orElseThrow().state();
    }

    @Test
    void modulesStartInDependencyOrderAndStopInReverse() {
        final ModuleRegistry registry = this.registry(
            new TestModule("c", this.log, null, "b"),
            new TestModule("b", this.log, null, "a"),
            new TestModule("a", this.log, null));
        registry.start(id -> true);
        assertEquals(List.of("enable a", "enable b", "enable c"), this.log);
        assertEquals(List.of("a", "b", "c"), registry.ids());
        this.log.clear();
        registry.stopAll();
        assertEquals(List.of("disable c", "disable b", "disable a"), this.log);
    }

    @Test
    void cyclesAreRefusedAndTheOtherModulesRun() {
        final ModuleRegistry registry = this.registry(
            new TestModule("x", this.log, null, "y"),
            new TestModule("y", this.log, null, "x"),
            new TestModule("z", this.log, null));
        registry.start(id -> true);
        assertEquals(ModuleRegistry.State.FAILED, this.state(registry, "x"));
        assertEquals(ModuleRegistry.State.FAILED, this.state(registry, "y"));
        assertTrue(registry.status("x").orElseThrow().reason().startsWith("dependency cycle"));
        assertEquals(ModuleRegistry.State.ENABLED, this.state(registry, "z"));
        assertEquals(ModuleRegistry.Kind.CYCLE, registry.enable("x").kind());
        assertEquals(List.of("enable z"), this.log);
    }

    @Test
    void aMissingDependencyKeepsTheModuleOffAndSaysWhy() {
        final ModuleRegistry registry = this.registry(new TestModule("m", this.log, null, "ghost"));
        registry.start(id -> true);
        final ModuleRegistry.Status status = registry.status("m").orElseThrow();
        assertEquals(ModuleRegistry.State.WAITING, status.state());
        assertTrue(status.reason().contains("ghost (not part of this oNetwork version)"), status.reason());
        assertEquals(ModuleRegistry.Kind.NEEDS, registry.enable("m").kind());
        assertEquals(List.of(), this.log);
    }

    @Test
    void aDisabledDependencyKeepsTheModuleWaitingUntilItIsEnabled() {
        final ModuleRegistry registry = this.registry(new TestModule("a", this.log, null), new TestModule("b", this.log, null, "a"));
        registry.start(id -> id.equals("b"));
        assertEquals(ModuleRegistry.State.WAITING, this.state(registry, "b"));
        assertTrue(registry.status("b").orElseThrow().reason().contains("a (disabled)"));
        assertEquals(ModuleRegistry.Kind.DONE, registry.enable("a").kind());
        assertEquals(ModuleRegistry.State.ENABLED, this.state(registry, "b"), "a waiting module starts with its dependency");
    }

    @Test
    void aFailingEnableIsRolledBackCompletelyAndTheOthersKeepRunning() {
        final TestModule broken = new TestModule("broken", this.log, TestModule.ServiceA.class);
        broken.failEnable = true;
        final ModuleRegistry registry = this.registry(broken, new TestModule("ok", this.log, TestModule.ServiceB.class));
        registry.start(id -> true);
        assertEquals(ModuleRegistry.State.FAILED, this.state(registry, "broken"));
        assertTrue(registry.status("broken").orElseThrow().reason().contains("enable failed on purpose"));
        assertEquals(ModuleRegistry.State.ENABLED, this.state(registry, "ok"));
        // Only the working module's registrations are left.
        assertEquals(1, this.core.bridge.listeners());
        assertEquals(1, this.core.bridge.tasks().size());
        assertEquals(List.of("ok"), this.core.commands.subtrees().stream().map(node -> node.getLiteral()).toList());
        assertTrue(this.core.services.get(TestModule.ServiceA.class).isEmpty());
        assertTrue(this.core.services.get(TestModule.ServiceB.class).isPresent());
        assertEquals(java.util.Set.of("ok-server"), this.core.servers.watched());
    }

    @Test
    void disableRemovesEverythingEvenWhenTheModuleThrows() {
        final TestModule module = new TestModule("a", this.log, TestModule.ServiceA.class);
        module.failDisable = true;
        final ModuleRegistry registry = this.registry(module);
        registry.start(id -> true);
        assertEquals(1, this.core.bridge.listeners());
        assertEquals(1, this.core.bridge.tasks().size());
        assertEquals(1, this.core.commands.subtrees().size());
        assertEquals(1, this.core.services.count("a"));
        assertEquals(1, this.core.servers.watched().size());
        assertEquals(ModuleRegistry.Kind.DONE, registry.disable("a").kind());
        assertEquals(0, this.core.bridge.listeners());
        assertEquals(0, this.core.bridge.tasks().size());
        assertEquals(0, this.core.commands.subtrees().size());
        assertEquals(0, this.core.services.count("a"));
        assertEquals(0, this.core.servers.watched().size());
        assertEquals(ModuleRegistry.State.DISABLED, this.state(registry, "a"));
    }

    @Test
    void modulesCanBeTurnedOnOffAndReloadedAtRuntime() {
        final TestModule module = new TestModule("a", this.log, null);
        final ModuleRegistry registry = this.registry(module);
        registry.start(id -> false);
        assertEquals(ModuleRegistry.State.DISABLED, this.state(registry, "a"));
        assertEquals(ModuleRegistry.Kind.DONE, registry.enable("a").kind());
        assertEquals(ModuleRegistry.Kind.ALREADY, registry.enable("a").kind());
        this.core.bridge.fire(new TestModule.Ping());
        assertEquals(1, module.pings.get());
        assertEquals(ModuleRegistry.Kind.DONE, registry.reload("a").kind());
        assertEquals(1, this.core.bridge.listeners(), "a reload never registers twice");
        this.core.bridge.fire(new TestModule.Ping());
        assertEquals(2, module.pings.get());
        assertEquals(ModuleRegistry.Kind.DONE, registry.disable("a").kind());
        assertEquals(ModuleRegistry.Kind.ALREADY, registry.disable("a").kind());
        assertEquals(ModuleRegistry.Kind.ALREADY, registry.reload("a").kind());
        this.core.bridge.fire(new TestModule.Ping());
        assertEquals(2, module.pings.get(), "a disabled module hears nothing");
        assertEquals(List.of("enable a", "disable a", "enable a", "disable a"), this.log);
    }

    @Test
    void unknownModulesAreReported() {
        final ModuleRegistry registry = this.registry(new TestModule("a", this.log, null));
        assertEquals(ModuleRegistry.Kind.UNKNOWN, registry.enable("nope").kind());
        assertEquals(ModuleRegistry.Kind.UNKNOWN, registry.disable("nope").kind());
        assertEquals(ModuleRegistry.Kind.UNKNOWN, registry.reload("nope").kind());
    }

    @Test
    void aModuleOthersNeedCantBeTurnedOff() {
        final ModuleRegistry registry = this.registry(new TestModule("a", this.log, null), new TestModule("b", this.log, null, "a"));
        registry.start(id -> true);
        final ModuleRegistry.Outcome outcome = registry.disable("a");
        assertEquals(ModuleRegistry.Kind.NEEDED_BY, outcome.kind());
        assertEquals(List.of("b"), outcome.modules());
        assertEquals(ModuleRegistry.State.ENABLED, this.state(registry, "a"));
        assertEquals(ModuleRegistry.Kind.DONE, registry.disable("b").kind());
        assertEquals(ModuleRegistry.Kind.DONE, registry.disable("a").kind());
    }

    @Test
    void reloadingADependencyRestartsItsDependents() {
        final ModuleRegistry registry = this.registry(
            new TestModule("a", this.log, null), new TestModule("b", this.log, null, "a"), new TestModule("c", this.log, null, "b"));
        registry.start(id -> true);
        this.log.clear();
        assertEquals(ModuleRegistry.Kind.DONE, registry.reload("a").kind());
        assertEquals(List.of("disable c", "disable b", "disable a", "enable a", "enable b", "enable c"), this.log);
        assertEquals(3, this.core.bridge.listeners());
    }

    @Test
    void aFailedModuleGetsAnotherChanceOnAFullRestart() {
        final TestModule module = new TestModule("a", this.log, null);
        module.failEnable = true;
        final ModuleRegistry registry = this.registry(module);
        registry.start(id -> true);
        assertEquals(ModuleRegistry.State.FAILED, this.state(registry, "a"));
        module.failEnable = false;
        registry.restart(id -> true);
        assertEquals(ModuleRegistry.State.ENABLED, this.state(registry, "a"));
    }

    @Test
    void aContextRefusesRegistrationsOnceClosed() {
        final TestModule module = new TestModule("a", this.log, null);
        final ModuleContextImpl context = this.core.context(module, "config-version: 1", this.folder);
        context.close();
        assertThrows(IllegalStateException.class, () -> context.listen(TestModule.Ping.class, (short) 0, ping -> { }));
        assertThrows(IllegalStateException.class, () -> context.repeat(java.time.Duration.ofSeconds(1), java.time.Duration.ofSeconds(1), () -> { }));
        assertEquals(0, this.core.bridge.listeners());
    }

    @Test
    void aModuleMustRegisterItsCommandsUnderItsId() {
        final ModuleContextImpl context = this.core.context(new TestModule("a", this.log, null), "config-version: 1", this.folder);
        final LiteralArgumentBuilder<com.velocitypowered.api.command.CommandSource> other = BrigadierCommand.literalArgumentBuilder("other");
        assertThrows(IllegalArgumentException.class, () -> context.command(other));
    }

    @Test
    void aFailingEventHandlerIsContained() {
        final ModuleContextImpl context = this.core.context(new TestModule("a", this.log, null), "config-version: 1", this.folder);
        context.listen(TestModule.Ping.class, (short) 0, ping -> {
            throw new IllegalStateException("handler failed on purpose");
        });
        assertDoesNotThrow(() -> this.core.bridge.fire(new TestModule.Ping()));
    }

    @Test
    void twoModulesCantProvideTheSameService() {
        final ModuleRegistry registry = this.registry(new TestModule("a", this.log, TestModule.ServiceA.class),
            new TestModule("b", this.log, TestModule.ServiceA.class));
        registry.start(id -> true);
        assertEquals(ModuleRegistry.State.ENABLED, this.state(registry, "a"));
        assertEquals(ModuleRegistry.State.FAILED, this.state(registry, "b"));
        assertEquals(1, this.core.bridge.listeners(), "the failed module's listener was removed");
    }

    @Test
    void twoModulesWithTheSameIdAreAProgrammingError() {
        assertThrows(IllegalArgumentException.class, () -> this.registry(new TestModule("a", this.log, null), new TestModule("a", this.log, null)));
    }

    @Test
    void moduleIdsAreValidated() {
        assertThrows(IllegalArgumentException.class, () -> new ModuleInfo("Join", "Join", "", "1", List.of()));
        assertThrows(IllegalArgumentException.class, () -> new ModuleInfo("join", "Join", "", "1", List.of("join")));
        assertThrows(IllegalArgumentException.class, () -> new ModuleInfo("join", "Join", "", "1", List.of("not valid")));
    }

    /** A context reports its module and offers no storage in 1.0.0. */
    @Test
    void contextsExposeTheirModule() {
        final ModuleContext context = this.core.context(new TestModule("a", this.log, null), "config-version: 1", this.folder);
        assertEquals("a", context.info().id());
        assertTrue(context.storage().isEmpty(), "no storage in 1.0.0");
    }
}
