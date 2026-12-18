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
            new TestModule("gamma", this.log, null, "beta"),
            new TestModule("beta", this.log, null, "alpha"),
            new TestModule("alpha", this.log, null));
        registry.start(id -> true);
        assertEquals(List.of("enable alpha", "enable beta", "enable gamma"), this.log);
        assertEquals(List.of("alpha", "beta", "gamma"), registry.ids());
        this.log.clear();
        registry.stopAll();
        assertEquals(List.of("disable gamma", "disable beta", "disable alpha"), this.log);
    }

    @Test
    void cyclesAreRefusedAndTheOtherModulesRun() {
        final ModuleRegistry registry = this.registry(
            new TestModule("xray", this.log, null, "yankee"),
            new TestModule("yankee", this.log, null, "xray"),
            new TestModule("zulu", this.log, null));
        registry.start(id -> true);
        assertEquals(ModuleRegistry.State.FAILED, this.state(registry, "xray"));
        assertEquals(ModuleRegistry.State.FAILED, this.state(registry, "yankee"));
        assertTrue(registry.status("xray").orElseThrow().reason().startsWith("dependency cycle"));
        assertEquals(ModuleRegistry.State.ENABLED, this.state(registry, "zulu"));
        assertEquals(ModuleRegistry.Kind.CYCLE, registry.enable("xray").kind());
        assertEquals(List.of("enable zulu"), this.log);
    }

    @Test
    void aMissingDependencyKeepsTheModuleOffAndSaysWhy() {
        final ModuleRegistry registry = this.registry(new TestModule("mike", this.log, null, "ghost"));
        registry.start(id -> true);
        final ModuleRegistry.Status status = registry.status("mike").orElseThrow();
        assertEquals(ModuleRegistry.State.WAITING, status.state());
        assertTrue(status.reason().contains("ghost (not part of this oNetwork version)"), status.reason());
        assertEquals(ModuleRegistry.Kind.NEEDS, registry.enable("mike").kind());
        assertEquals(List.of(), this.log);
    }

    @Test
    void aDisabledDependencyKeepsTheModuleWaitingUntilItIsEnabled() {
        final ModuleRegistry registry = this.registry(new TestModule("alpha", this.log, null), new TestModule("beta", this.log, null, "alpha"));
        registry.start(id -> id.equals("beta"));
        assertEquals(ModuleRegistry.State.WAITING, this.state(registry, "beta"));
        assertTrue(registry.status("beta").orElseThrow().reason().contains("alpha (disabled)"));
        assertEquals(ModuleRegistry.Kind.DONE, registry.enable("alpha").kind());
        assertEquals(ModuleRegistry.State.ENABLED, this.state(registry, "beta"), "a waiting module starts with its dependency");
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
        final TestModule module = new TestModule("alpha", this.log, TestModule.ServiceA.class);
        module.failDisable = true;
        final ModuleRegistry registry = this.registry(module);
        registry.start(id -> true);
        assertEquals(1, this.core.bridge.listeners());
        assertEquals(1, this.core.bridge.tasks().size());
        assertEquals(1, this.core.commands.subtrees().size());
        assertEquals(1, this.core.services.count("alpha"));
        assertEquals(1, this.core.servers.watched().size());
        assertEquals(ModuleRegistry.Kind.DONE, registry.disable("alpha").kind());
        assertEquals(0, this.core.bridge.listeners());
        assertEquals(0, this.core.bridge.tasks().size());
        assertEquals(0, this.core.commands.subtrees().size());
        assertEquals(0, this.core.services.count("alpha"));
        assertEquals(0, this.core.servers.watched().size());
        assertEquals(ModuleRegistry.State.DISABLED, this.state(registry, "alpha"));
    }

    @Test
    void modulesCanBeTurnedOnOffAndReloadedAtRuntime() {
        final TestModule module = new TestModule("alpha", this.log, null);
        final ModuleRegistry registry = this.registry(module);
        registry.start(id -> false);
        assertEquals(ModuleRegistry.State.DISABLED, this.state(registry, "alpha"));
        assertEquals(ModuleRegistry.Kind.DONE, registry.enable("alpha").kind());
        assertEquals(ModuleRegistry.Kind.ALREADY, registry.enable("alpha").kind());
        this.core.bridge.fire(new TestModule.Ping());
        assertEquals(1, module.pings.get());
        assertEquals(ModuleRegistry.Kind.DONE, registry.reload("alpha").kind());
        assertEquals(1, this.core.bridge.listeners(), "a reload never registers twice");
        this.core.bridge.fire(new TestModule.Ping());
        assertEquals(2, module.pings.get());
        assertEquals(ModuleRegistry.Kind.DONE, registry.disable("alpha").kind());
        assertEquals(ModuleRegistry.Kind.ALREADY, registry.disable("alpha").kind());
        assertEquals(ModuleRegistry.Kind.ALREADY, registry.reload("alpha").kind());
        this.core.bridge.fire(new TestModule.Ping());
        assertEquals(2, module.pings.get(), "a disabled module hears nothing");
        assertEquals(List.of("enable alpha", "disable alpha", "enable alpha", "disable alpha"), this.log);
    }

    @Test
    void unknownModulesAreReported() {
        final ModuleRegistry registry = this.registry(new TestModule("alpha", this.log, null));
        assertEquals(ModuleRegistry.Kind.UNKNOWN, registry.enable("nope").kind());
        assertEquals(ModuleRegistry.Kind.UNKNOWN, registry.disable("nope").kind());
        assertEquals(ModuleRegistry.Kind.UNKNOWN, registry.reload("nope").kind());
    }

    @Test
    void aModuleOthersNeedCantBeTurnedOff() {
        final ModuleRegistry registry = this.registry(new TestModule("alpha", this.log, null), new TestModule("beta", this.log, null, "alpha"));
        registry.start(id -> true);
        final ModuleRegistry.Outcome outcome = registry.disable("alpha");
        assertEquals(ModuleRegistry.Kind.NEEDED_BY, outcome.kind());
        assertEquals(List.of("beta"), outcome.modules());
        assertEquals(ModuleRegistry.State.ENABLED, this.state(registry, "alpha"));
        assertEquals(ModuleRegistry.Kind.DONE, registry.disable("beta").kind());
        assertEquals(ModuleRegistry.Kind.DONE, registry.disable("alpha").kind());
    }

    @Test
    void reloadingADependencyRestartsItsDependents() {
        final ModuleRegistry registry = this.registry(
            new TestModule("alpha", this.log, null), new TestModule("beta", this.log, null, "alpha"), new TestModule("gamma", this.log, null, "beta"));
        registry.start(id -> true);
        this.log.clear();
        assertEquals(ModuleRegistry.Kind.DONE, registry.reload("alpha").kind());
        assertEquals(List.of("disable gamma", "disable beta", "disable alpha", "enable alpha", "enable beta", "enable gamma"), this.log);
        assertEquals(3, this.core.bridge.listeners());
    }

    @Test
    void aFailedModuleGetsAnotherChanceOnAFullRestart() {
        final TestModule module = new TestModule("alpha", this.log, null);
        module.failEnable = true;
        final ModuleRegistry registry = this.registry(module);
        registry.start(id -> true);
        assertEquals(ModuleRegistry.State.FAILED, this.state(registry, "alpha"));
        module.failEnable = false;
        registry.restart(id -> true);
        assertEquals(ModuleRegistry.State.ENABLED, this.state(registry, "alpha"));
    }

    @Test
    void aContextRefusesRegistrationsOnceClosed() {
        final TestModule module = new TestModule("alpha", this.log, null);
        final ModuleContextImpl context = this.core.context(module, "config-version: 1", this.folder);
        context.close();
        assertThrows(IllegalStateException.class, () -> context.listen(TestModule.Ping.class, (short) 0, ping -> { }));
        assertThrows(IllegalStateException.class, () -> context.repeat(java.time.Duration.ofSeconds(1), java.time.Duration.ofSeconds(1), () -> { }));
        assertEquals(0, this.core.bridge.listeners());
    }

    @Test
    void aModuleMustRegisterItsCommandsUnderItsId() {
        final ModuleContextImpl context = this.core.context(new TestModule("alpha", this.log, null), "config-version: 1", this.folder);
        final LiteralArgumentBuilder<com.velocitypowered.api.command.CommandSource> other = BrigadierCommand.literalArgumentBuilder("other");
        assertThrows(IllegalArgumentException.class, () -> context.command(other));
    }

    @Test
    void aFailingEventHandlerIsContained() {
        final ModuleContextImpl context = this.core.context(new TestModule("alpha", this.log, null), "config-version: 1", this.folder);
        context.listen(TestModule.Ping.class, (short) 0, ping -> {
            throw new IllegalStateException("handler failed on purpose");
        });
        assertDoesNotThrow(() -> this.core.bridge.fire(new TestModule.Ping()));
    }

    @Test
    void twoModulesCantProvideTheSameService() {
        final ModuleRegistry registry = this.registry(new TestModule("alpha", this.log, TestModule.ServiceA.class),
            new TestModule("beta", this.log, TestModule.ServiceA.class));
        registry.start(id -> true);
        assertEquals(ModuleRegistry.State.ENABLED, this.state(registry, "alpha"));
        assertEquals(ModuleRegistry.State.FAILED, this.state(registry, "beta"));
        assertEquals(1, this.core.bridge.listeners(), "the failed module's listener was removed");
    }

    @Test
    void twoModulesWithTheSameIdAreAProgrammingError() {
        assertThrows(IllegalArgumentException.class, () -> this.registry(new TestModule("alpha", this.log, null), new TestModule("alpha", this.log, null)));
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
        final ModuleContext context = this.core.context(new TestModule("alpha", this.log, null), "config-version: 1", this.folder);
        assertEquals("alpha", context.info().id());
        assertTrue(context.storage().isEmpty(), "no storage in 1.0.0");
    }
}
