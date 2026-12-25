package de.drhadrian.oNetwork.core;

import com.velocitypowered.api.event.EventHandler;
import de.drhadrian.oNetwork.api.module.TaskHandle;
import org.jspecify.annotations.Nullable;

import java.time.Duration;

/**
 * The few proxy operations the module system needs. Velocity's implementation is {@link VelocityBridge};
 * tests use a fake that counts what is registered.
 */
public interface ProxyBridge {

    /** Subscribes {@code handler}; the returned action unsubscribes it. */
    <E> Runnable listen(Class<E> event, short priority, EventHandler<E> handler);

    /** Runs {@code task} after {@code delay}, then every {@code period} if one is given. */
    TaskHandle schedule(Duration delay, @Nullable Duration period, Runnable task);
}
