package pl.coderion.pgrestorecheck.notify;

import java.time.Duration;

import pl.coderion.pgrestorecheck.report.RunReport;
import pl.coderion.pgrestorecheck.report.RunReport.TargetReport;

/** The short text about a run that chat and e-mail notifications share. */
final class RunSummary {

    private RunSummary() {}

    /** The first line is bold in the markup of Google Chat and Slack. */
    static String text(RunReport r) {
        StringBuilder sb = new StringBuilder();
        sb.append("*pg-restore-check: ").append(r.status()).append("*\n");
        if (r.source() != null && r.source().file() != null) {
            sb.append("Backup: ").append(r.source().file());
            if (r.source().ageSeconds() != null) {
                sb.append(" (age ")
                        .append(Duration.ofSeconds(r.source().ageSeconds()).toHours())
                        .append(" h)");
            }
            sb.append('\n');
        }
        r.problems().forEach(p -> sb.append("- ").append(p).append('\n'));
        for (TargetReport t : r.targets()) {
            sb.append(t.ok() ? "OK " : "FAILED ")
                    .append(t.name())
                    .append(" (")
                    .append(t.image())
                    .append(')');
            if (t.restoreMs() != null) {
                sb.append(", restore ").append(t.restoreMs() / 1000).append(" s");
            }
            sb.append('\n');
            if (!t.ok() && t.message() != null) {
                sb.append("  ").append(t.message()).append('\n');
            }
            t.warnings().forEach(w -> sb.append("  warning: ").append(w).append('\n'));
            t.checks().stream()
                    .filter(c -> c.status().name().equals("FAILED"))
                    .forEach(c ->
                            sb.append("  check ")
                                    .append(c.name())
                                    .append(": ")
                                    .append(c.message())
                                    .append('\n'));
        }
        sb.append("Run ").append(r.runId());
        return sb.toString();
    }
}
