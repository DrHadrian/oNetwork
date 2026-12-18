package de.drhadrian.oNetwork.core;

import com.velocitypowered.api.command.BrigadierCommand;
import de.drhadrian.oNetwork.api.module.Module;
import de.drhadrian.oNetwork.api.module.ModuleContext;
import de.drhadrian.oNetwork.api.module.ModuleInfo;
import org.jspecify.annotations.Nullable;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/** A module that registers one of everything, and can be told to fail. */
final class TestModule implements Module {

    /** The event test modules listen to. */
    record Ping() {
    }

    /** Service types test modules can offer. */
    interface ServiceA {
    }

    interface ServiceB {
    }

    private final ModuleInfo info;
    private final List<String> log;
    private final @Nullable Class<?> provides;
    volatile boolean failEnable;
    volatile boolean failDisable;
    final AtomicInteger pings = new AtomicInteger();

    TestModule(final String id, final List<String> log, final @Nullable Class<?> provides, final String... dependencies) {
        this.info = new ModuleInfo(id, id, "test module " + id, "1.0.0", List.of(dependencies));
        this.log = log;
        this.provides = provides;
    }

    @Override
    public ModuleInfo info() {
        return this.info;
    }

    @Override
    @SuppressWarnings("unchecked")
    public void enable(final ModuleContext context) {
        this.log.add("enable " + this.info.id());
        context.listen(Ping.class, (short) 0, ping -> this.pings.incrementAndGet());
        context.repeat(Duration.ofSeconds(1), Duration.ofSeconds(1), () -> { });
        context.command(BrigadierCommand.literalArgumentBuilder(this.info.id()));
        context.servers().watch(List.of(this.info.id() + "-server"));
        if (this.provides != null) {
            final Object service = java.lang.reflect.Proxy.newProxyInstance(this.provides.getClassLoader(),
                new Class<?>[] {this.provides}, (proxy, method, args) -> null);
            context.services().provide((Class<Object>) this.provides, service);
        }
        if (this.failEnable) {
            throw new IllegalStateException("enable failed on purpose");
        }
    }

    @Override
    public void disable(final ModuleContext context) {
        this.log.add("disable " + this.info.id());
        if (this.failDisable) {
            throw new IllegalStateException("disable failed on purpose");
        }
    }
}
