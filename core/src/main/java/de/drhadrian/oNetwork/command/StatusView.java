package de.drhadrian.oNetwork.command;

import com.velocitypowered.api.command.CommandSource;
import de.drhadrian.oNetwork.api.health.HealthCheck;
import de.drhadrian.oNetwork.api.text.Msg;
import de.drhadrian.oNetwork.api.text.Texts;
import de.drhadrian.oNetwork.health.HealthReport;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.translation.Argument;

import java.util.Locale;

/**
 * Shows a {@link HealthReport}: the core's lines, then one block per module, then the summary. The
 * console gets the same as plain English lines.
 */
final class StatusView {

    private StatusView() {
    }

    static void send(final Texts texts, final CommandSource source, final HealthReport report) {
        final Locale locale = texts.locale(source);
        texts.send(source, Msg.of("onetwork.status.header"));
        for (final HealthReport.Line line : report.core()) {
            texts.send(source, line("onetwork.status.line-", line.name(), line.result()));
        }
        for (final HealthReport.ModuleGroup group : report.modules()) {
            texts.send(source, Msg.of("onetwork.status.module",
                Argument.string("name", group.name()),
                Argument.string("version", group.version()),
                Argument.component("state", Msg.of("onetwork.module.state." + group.state()))));
            if (group.reason() != null) {
                final String key = "failed".equals(group.state()) ? "onetwork.status.module-reason-fail" : "onetwork.status.module-reason-warn";
                texts.send(source, Msg.of(key, Argument.string("reason", group.reason())));
            }
            for (final HealthReport.Line line : group.lines()) {
                texts.send(source, line("onetwork.status.sub-line-", line.name(), line.result()));
            }
        }
        texts.send(source, Msg.of("onetwork.status.summary",
            Argument.component("ok", texts.format().integer(report.ok(), locale)),
            Argument.component("warnings", texts.format().integer(report.warnings(), locale)),
            Argument.component("failed", texts.format().integer(report.failed(), locale)),
            Argument.component("duration", Component.text(report.took().toMillis() + " ms"))));
    }

    private static Component line(final String keyPrefix, final Component name, final HealthCheck.Result result) {
        final String suffix = switch (result.state()) {
            case OK -> "ok";
            case WARN -> "warn";
            case FAIL -> "fail";
        };
        return Msg.of(keyPrefix + suffix,
            Argument.component("name", name),
            Argument.component("value", result.value()),
            Argument.component("reason", result.reason() == null ? Component.empty() : result.reason()));
    }
}
