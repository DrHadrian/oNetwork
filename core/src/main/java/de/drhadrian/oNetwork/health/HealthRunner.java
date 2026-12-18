package de.drhadrian.oNetwork.health;

import de.drhadrian.oNetwork.api.health.HealthCheck;
import net.kyori.adventure.text.Component;
import org.slf4j.Logger;

import java.util.ArrayList;
import java.util.List;

/** Runs checks; an exception inside a check counts as a failure and is logged with its stack trace. */
public final class HealthRunner {

    private HealthRunner() {
    }

    /**
     * @param keyPrefix lang key prefix of the check names ({@code onetwork.status.check.} or {@code onetwork.join.check.})
     * @param fastOnly  run only fast checks (startup, reload)
     */
    public static List<HealthReport.Line> run(final List<HealthCheck> checks, final String keyPrefix, final boolean fastOnly, final Logger logger) {
        final List<HealthReport.Line> lines = new ArrayList<>(checks.size());
        for (final HealthCheck check : checks) {
            if (fastOnly && !check.fast()) {
                continue;
            }
            final Component name = Component.translatable(keyPrefix + check.id());
            HealthCheck.Result result;
            try {
                result = check.run();
                if (result == null) {
                    throw new IllegalStateException("the check returned no result");
                }
            } catch (final Exception | LinkageError e) {
                logger.error("Health check {} failed", check.id(), e);
                result = HealthCheck.Result.fail(Component.translatable("onetwork.status.value.error"), Component.text(String.valueOf(e)));
            }
            lines.add(new HealthReport.Line(name, result));
        }
        return lines;
    }
}
