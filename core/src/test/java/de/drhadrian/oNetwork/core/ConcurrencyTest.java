package de.drhadrian.oNetwork.core;

import de.drhadrian.oNetwork.api.server.Reachability;
import de.drhadrian.oNetwork.testing.TestCore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Many threads at once, as on Velocity (events, commands and pings run on different threads). */
class ConcurrencyTest {

    @TempDir
    Path folder;

    @Test
    void reloadsDuringTrafficNeverLeakOrDoubleListeners() throws Exception {
        final TestCore core = new TestCore(null);
        final List<String> log = new CopyOnWriteArrayList<>();
        final TestModule module = new TestModule("alpha", log, TestModule.ServiceA.class);
        final ModuleRegistry registry = new ModuleRegistry(List.of(module), m -> core.context(m, "config-version: 1", this.folder),
            LoggerFactory.getLogger("test"));
        registry.start(id -> true);
        final AtomicBoolean stop = new AtomicBoolean();
        final ExecutorService pool = Executors.newFixedThreadPool(8);
        final CountDownLatch ready = new CountDownLatch(6);
        final List<Future<?>> traffic = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            traffic.add(pool.submit(() -> {
                ready.countDown();
                while (!stop.get()) {
                    core.bridge.fire(new TestModule.Ping());
                    registry.statuses();
                    core.services.get(TestModule.ServiceA.class);
                }
                return null;
            }));
        }
        ready.await(5, TimeUnit.SECONDS);
        final Future<?> reloads = pool.submit(() -> {
            for (int i = 0; i < 200; i++) {
                registry.reload("alpha");
            }
            return null;
        });
        reloads.get(30, TimeUnit.SECONDS);
        stop.set(true);
        for (final Future<?> future : traffic) {
            future.get(10, TimeUnit.SECONDS);
        }
        pool.shutdown();
        assertEquals(ModuleRegistry.State.ENABLED, registry.status("alpha").orElseThrow().state());
        assertEquals(1, core.bridge.listeners());
        assertEquals(1, core.bridge.tasks().size());
        assertEquals(1, core.services.count("alpha"));
    }

    @Test
    void concurrentEnableAndDisableLeaveAConsistentState() throws Exception {
        final TestCore core = new TestCore(null);
        final TestModule module = new TestModule("alpha", new CopyOnWriteArrayList<>(), null);
        final ModuleRegistry registry = new ModuleRegistry(List.of(module), m -> core.context(m, "config-version: 1", this.folder),
            LoggerFactory.getLogger("test"));
        registry.start(id -> false);
        final ExecutorService pool = Executors.newFixedThreadPool(8);
        final List<Future<?>> futures = new ArrayList<>();
        for (int i = 0; i < 400; i++) {
            final boolean on = i % 2 == 0;
            futures.add(pool.submit(() -> on ? registry.enable("alpha") : registry.disable("alpha")));
        }
        for (final Future<?> future : futures) {
            future.get(30, TimeUnit.SECONDS);
        }
        pool.shutdown();
        final boolean enabled = registry.status("alpha").orElseThrow().state() == ModuleRegistry.State.ENABLED;
        assertEquals(enabled ? 1 : 0, core.bridge.listeners());
        assertEquals(enabled ? 1 : 0, core.commands.subtrees().size());
    }

    @Test
    void manyPingResultsAtOnceKeepTheLastState() throws Exception {
        final TestCore core = new TestCore(null);
        core.registered.add("lobby");
        core.servers.watch("join", List.of("lobby"));
        final ExecutorService pool = Executors.newFixedThreadPool(8);
        final List<Future<?>> futures = new ArrayList<>();
        for (int i = 0; i < 2000; i++) {
            final int n = i;
            futures.add(pool.submit(() -> {
                core.states.put("lobby", n % 2 == 0 ? Reachability.up(n, 100, Instant.now()) : Reachability.down(Instant.now()));
                core.servers.pingAll();
                core.servers.of("lobby");
                return null;
            }));
        }
        for (final Future<?> future : futures) {
            future.get(30, TimeUnit.SECONDS);
        }
        pool.shutdown();
        core.states.put("lobby", Reachability.up(1, 100, Instant.now()));
        core.servers.pingAll();
        assertEquals(Reachability.State.UP, core.servers.of("lobby").state());
    }
}
