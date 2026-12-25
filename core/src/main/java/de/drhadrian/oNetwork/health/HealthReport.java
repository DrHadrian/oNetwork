package de.drhadrian.oNetwork.health;

import de.drhadrian.oNetwork.api.health.HealthCheck;
import net.kyori.adventure.text.Component;
import org.jspecify.annotations.Nullable;

import java.time.Duration;
import java.util.List;

/**
 * The result of running health checks: the core's lines, then one group per module.
 *
 * @param core    the core's lines
 * @param modules one group per module
 * @param took    how long the checks took
 */
public record HealthReport(List<Line> core, List<ModuleGroup> modules, Duration took) {

    /** One check's outcome under its display name. */
    public record Line(Component name, HealthCheck.Result result) {
    }

    /**
     * A module's block.
     *
     * @param id      module id
     * @param name    display name
     * @param version module version
     * @param state   enabled, disabled, failed or waiting (lang key suffix)
     * @param reason  why it failed or waits
     * @param lines   its checks (only while enabled)
     */
    public record ModuleGroup(String id, String name, String version, String state, @Nullable String reason, List<Line> lines) {
    }

    private long count(final HealthCheck.State state) {
        long count = this.core.stream().filter(line -> line.result().state() == state).count();
        for (final ModuleGroup group : this.modules) {
            count += group.lines().stream().filter(line -> line.result().state() == state).count();
            if (state == HealthCheck.State.FAIL && "failed".equals(group.state())) {
                count++;
            }
            if (state == HealthCheck.State.WARN && "waiting".equals(group.state())) {
                count++;
            }
        }
        return count;
    }

    public long ok() {
        return this.count(HealthCheck.State.OK);
    }

    public long warnings() {
        return this.count(HealthCheck.State.WARN);
    }

    public long failed() {
        return this.count(HealthCheck.State.FAIL);
    }
}
