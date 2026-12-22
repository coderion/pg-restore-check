package pl.coderion.pgrestorecheck.report;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import pl.coderion.pgrestorecheck.report.ReportStore.Stored;
import pl.coderion.pgrestorecheck.report.RunReport.TargetReport;

import static pl.coderion.pgrestorecheck.report.HtmlReportRenderer.badge;
import static pl.coderion.pgrestorecheck.report.HtmlReportRenderer.duration;
import static pl.coderion.pgrestorecheck.report.HtmlReportRenderer.esc;
import static pl.coderion.pgrestorecheck.report.HtmlReportRenderer.instant;

/**
 * Renders the list of recent runs as one self-contained HTML page: no scripts, no external
 * resources, a restrictive Content-Security-Policy, every value escaped. It refreshes itself every
 * minute (a plain {@code <meta>} refresh).
 */
public final class RunsPageRenderer {

    private static final String EXTRA_CSS =
            """
            .summary{display:flex;gap:24px;flex-wrap:wrap}
            .summary div{min-width:160px}.summary b{display:block;font-size:12px;color:var(--mut);\
            font-weight:600;text-transform:uppercase}
            a{color:inherit}
            """;

    private RunsPageRenderer() {}

    /**
     * @param runs newest first
     * @param detailsPrefix prefix of the link to one run; the report id is appended
     */
    public static String render(List<Stored> runs, Instant now, String detailsPrefix) {
        StringBuilder h = new StringBuilder(8192);
        h.append("<!DOCTYPE html>\n<html lang=\"en\">\n<head>\n<meta charset=\"utf-8\">\n");
        h.append("<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">\n");
        h.append("<meta http-equiv=\"refresh\" content=\"60\">\n");
        h.append(
                "<meta http-equiv=\"Content-Security-Policy\" content=\"default-src 'none'; "
                        + "style-src 'unsafe-inline'\">\n");
        h.append("<title>pg-restore-check: runs</title>\n<style>")
                .append(HtmlReportRenderer.CSS)
                .append(EXTRA_CSS)
                .append("</style>\n</head>\n<body>\n<main>\n");
        h.append("<h1>Backup restore checks</h1>\n");

        if (runs.isEmpty()) {
            h.append(
                    "<p class=\"muted\">No runs yet. A report appears here after the first run.</p>\n");
        } else {
            summary(h, runs, now);
            table(h, runs, detailsPrefix);
        }
        h.append("<footer class=\"muted\">Showing the ")
                .append(runs.size())
                .append(" most recent run(s) · refreshes every minute</footer>\n");
        h.append("</main>\n</body>\n</html>\n");
        return h.toString();
    }

    private static void summary(StringBuilder h, List<Stored> runs, Instant now) {
        RunReport latest = runs.get(0).report();
        Stored lastOk =
                runs.stream()
                        .filter(s -> s.report().status() == RunStatus.OK)
                        .findFirst()
                        .orElse(null);
        h.append("<div class=\"card summary\">\n");
        h.append("<div><b>Latest run</b>")
                .append(badge(latest.status().name()))
                .append(" <span class=\"muted\">")
                .append(esc(ago(latest.startedAt(), now)))
                .append("</span></div>\n");
        h.append("<div><b>Last success</b>");
        if (lastOk == null) {
            h.append("<span class=\"muted\">none in the shown runs</span>");
        } else {
            h.append(esc(ago(lastOk.report().finishedAt(), now)));
        }
        h.append("</div>\n</div>\n");
    }

    private static void table(StringBuilder h, List<Stored> runs, String detailsPrefix) {
        h.append("<table>\n<tr><th>Started (UTC)</th><th>Status</th><th>Took</th><th>Backup</th>")
                .append("<th>Targets</th><th>Failed checks</th><th></th></tr>\n");
        for (Stored s : runs) {
            RunReport r = s.report();
            h.append("<tr><td>")
                    .append(esc(instant(r.startedAt())))
                    .append("</td><td>")
                    .append(badge(r.status().name()))
                    .append(reason(r))
                    .append("</td><td class=\"num\">")
                    .append(esc(duration(r.durationMs())))
                    .append("</td><td>")
                    .append(backup(r))
                    .append("</td><td>")
                    .append(targets(r))
                    .append("</td><td class=\"num\">")
                    .append(r.failedChecks())
                    .append("</td><td><a href=\"")
                    .append(esc(detailsPrefix + s.id()))
                    .append("\">details</a></td></tr>\n");
        }
        h.append("</table>\n");
    }

    /** Why a run did not succeed: the first problem of the report, shortened. */
    private static String reason(RunReport r) {
        if (r.status() == RunStatus.OK || r.problems() == null || r.problems().isEmpty()) {
            return "";
        }
        String text = r.problems().get(0);
        if (text.length() > 120) {
            text = text.substring(0, 120) + "…";
        }
        return "<div class=\"muted\" style=\"font-size:12px;margin-top:4px\">"
                + esc(text)
                + "</div>";
    }

    private static String backup(RunReport r) {
        if (r.source() == null || r.source().file() == null) {
            return "<span class=\"muted\">none</span>";
        }
        String age =
                r.source().ageSeconds() == null
                        ? ""
                        : " <span class=\"muted\">("
                                + esc(duration(r.source().ageSeconds() * 1000))
                                + " old)</span>";
        return "<code>" + esc(r.source().file()) + "</code>" + age;
    }

    private static String targets(RunReport r) {
        if (r.targets() == null || r.targets().isEmpty()) {
            return "<span class=\"muted\">none</span>";
        }
        StringBuilder sb = new StringBuilder();
        for (TargetReport t : r.targets()) {
            if (sb.length() > 0) {
                sb.append("<br>");
            }
            sb.append(esc(t.name())).append(t.ok() ? " ✓" : " ✗");
        }
        return sb.toString();
    }

    private static String ago(Instant then, Instant now) {
        if (then == null) {
            return "unknown";
        }
        long seconds = Math.max(0, Duration.between(then, now).toSeconds());
        return duration(seconds * 1000) + " ago";
    }
}
