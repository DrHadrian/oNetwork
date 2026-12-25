package de.drhadrian.oNetwork.core;

import com.velocitypowered.api.event.EventHandler;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.scheduler.ScheduledTask;
import com.velocitypowered.api.scheduler.Scheduler;
import de.drhadrian.oNetwork.api.module.TaskHandle;
import org.jspecify.annotations.Nullable;

import java.time.Duration;

/** {@link ProxyBridge} on Velocity's event manager and scheduler, registered for the oNetwork plugin. */
public final class VelocityBridge implements ProxyBridge {

    private final ProxyServer proxy;
    private final Object plugin;

    public VelocityBridge(final ProxyServer proxy, final Object plugin) {
        this.proxy = proxy;
        this.plugin = plugin;
    }

    @Override
    public <E> Runnable listen(final Class<E> event, final short priority, final EventHandler<E> handler) {
        this.proxy.getEventManager().register(this.plugin, event, priority, handler);
        return () -> this.proxy.getEventManager().unregister(this.plugin, handler);
    }

    @Override
    public TaskHandle schedule(final Duration delay, final @Nullable Duration period, final Runnable task) {
        final Scheduler.TaskBuilder builder = this.proxy.getScheduler().buildTask(this.plugin, task).delay(delay);
        if (period != null) {
            builder.repeat(period);
        }
        final ScheduledTask scheduled = builder.schedule();
        return scheduled::cancel;
    }
}
