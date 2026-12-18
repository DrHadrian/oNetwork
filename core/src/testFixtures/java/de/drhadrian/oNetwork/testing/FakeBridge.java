package de.drhadrian.oNetwork.testing;

import com.velocitypowered.api.event.EventHandler;
import de.drhadrian.oNetwork.api.module.TaskHandle;
import de.drhadrian.oNetwork.core.ProxyBridge;
import org.jspecify.annotations.Nullable;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/** A proxy bridge that keeps listeners and tasks in lists, so tests can fire events, run tasks and count registrations. */
public final class FakeBridge implements ProxyBridge {

    /** A scheduled task; {@link #run()} runs it once (as the scheduler would). */
    public record FakeTask(Duration delay, @Nullable Duration period, Runnable task) {
        public void run() {
            this.task.run();
        }
    }

    private final Map<Class<?>, List<EventHandler<?>>> handlers = new ConcurrentHashMap<>();
    private final List<FakeTask> tasks = new CopyOnWriteArrayList<>();

    @Override
    public <E> Runnable listen(final Class<E> event, final short priority, final EventHandler<E> handler) {
        this.handlers.computeIfAbsent(event, e -> new CopyOnWriteArrayList<>()).add(handler);
        return () -> this.handlers.getOrDefault(event, List.of()).remove(handler);
    }

    @Override
    public TaskHandle schedule(final Duration delay, final @Nullable Duration period, final Runnable task) {
        final FakeTask fake = new FakeTask(delay, period, task);
        this.tasks.add(fake);
        return () -> this.tasks.remove(fake);
    }

    /** Fires {@code event} to every listener of exactly its class. */
    @SuppressWarnings("unchecked")
    public <E> void fire(final E event) {
        for (final EventHandler<?> handler : this.handlers.getOrDefault(event.getClass(), List.of())) {
            ((EventHandler<E>) handler).execute(event);
        }
    }

    /** Listeners currently registered. */
    public int listeners() {
        return this.handlers.values().stream().mapToInt(List::size).sum();
    }

    /** Listeners currently registered for {@code event}. */
    public int listeners(final Class<?> event) {
        return this.handlers.getOrDefault(event, List.of()).size();
    }

    /** Tasks not cancelled yet. */
    public List<FakeTask> tasks() {
        return new ArrayList<>(this.tasks);
    }
}
