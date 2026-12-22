package pl.coderion.pgrestorecheck.report;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;

import pl.coderion.pgrestorecheck.check.CheckResult;
import pl.coderion.pgrestorecheck.check.CheckStatus;
import pl.coderion.pgrestorecheck.report.RunReport.SourceReport;
import pl.coderion.pgrestorecheck.report.RunReport.TableCount;
import pl.coderion.pgrestorecheck.report.RunReport.TargetReport;

/**
 * Renders a {@link RunReport} as one self-contained HTML page for humans: no scripts, no external
 * resources, a restrictive Content-Security-Policy. Every value that comes from the run (file
 * names, check messages, error text) is HTML-escaped.
 */
public final class HtmlReportRenderer {

    private static final DateTimeFormatter TIME =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss 'UTC'").withZone(ZoneOffset.UTC);

    /** The only link in the page: a plain, discreet anchor in the footer. */
    static final String HOME_URL = "https://www.coderion.pl";

    static final String CSS =
            """
            :root{color-scheme:light dark;--ok:#1a7f37;--bad:#cf222e;--err:#9a6700;--mut:#6e7781;\
            --line:#d0d7de;--bg:#fff;--fg:#1f2328;--card:#f6f8fa}
            @media (prefers-color-scheme:dark){:root{--ok:#3fb950;--bad:#f85149;--err:#d29922;\
            --mut:#8b949e;--line:#30363d;--bg:#0d1117;--fg:#e6edf3;--card:#161b22}}
            *{box-sizing:border-box}
            body{font:15px/1.5 system-ui,-apple-system,"Segoe UI",Roboto,sans-serif;margin:0;\
            background:var(--bg);color:var(--fg)}
            main{max-width:960px;margin:0 auto;padding:24px 16px 48px}
            h1{font-size:22px;margin:0 0 4px}h2{font-size:17px;margin:32px 0 8px}
            .muted{color:var(--mut)}
            .badge{display:inline-block;padding:2px 10px;border-radius:12px;color:#fff;\
            font-weight:600;font-size:13px;vertical-align:middle}
            .OK,.PASSED{background:var(--ok)}.FAILED{background:var(--bad)}.ERROR{background:var(--err)}
            .card{background:var(--card);border:1px solid var(--line);border-radius:8px;\
            padding:12px 16px;margin:8px 0}
            table{border-collapse:collapse;width:100%;margin:8px 0}
            th,td{text-align:left;padding:6px 10px;border-bottom:1px solid var(--line);\
            vertical-align:top}
            th{font-weight:600;color:var(--mut);font-size:13px;width:1%;white-space:nowrap}
            .grid th{width:200px}
            td.num{text-align:right;white-space:nowrap}
            code{font:13px ui-monospace,SFMono-Regular,Menlo,Consolas,monospace;\
            word-break:break-all}
            ul{margin:4px 0;padding-left:20px}
            details{margin:12px 0}summary{cursor:pointer;font-weight:600;padding:4px 0}
            footer{margin-top:32px;font-size:13px}
            footer a{color:inherit;text-decoration:underline dotted}
            .back{font-size:13px;margin:0 0 8px}.back a{color:inherit}
            """;

    private HtmlReportRenderer() {}

    public static String render(RunReport r) {
        return render(r, null, null);
    }

    /**
     * @param backHref when not {@code null}, the page is part of the web UI: it links back to the
     *     list of runs and shows times in the browser's time zone (report files stay script-free)
     * @param jsonHref when not {@code null}, a link to this run as JSON is shown next to it
     */
    public static String render(RunReport r, String backHref, String jsonHref) {
        StringBuilder h = new StringBuilder(8192);
        boolean ui = backHref != null;
        // a <title> cannot be rewritten per element, so the UI leaves the time out of it
        String title =
                "pg-restore-check: "
                        + r.status()
                        + (ui ? "" : " (" + TIME.format(r.startedAt()) + ")");
        h.append("<!DOCTYPE html>\n<html lang=\"en\">\n<head>\n<meta charset=\"utf-8\">\n");
        h.append("<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">\n");
        h.append(
                        "<meta http-equiv=\"Content-Security-Policy\" content=\"default-src 'none'; "
                                + "style-src 'unsafe-inline'")
                .append(ui ? "; " + BrowserTime.CSP_SOURCE : "")
                .append("\">\n");
        h.append("<title>")
                .append(esc(title))
                .append("</title>\n<style>")
                .append(CSS)
                .append("</style>\n</head>\n<body>\n<main>\n");
        if (backHref != null) {
            h.append("<p class=\"back\"><a href=\"")
                    .append(esc(backHref))
                    .append("\">← All runs</a>");
            if (jsonHref != null) {
                h.append(" · <a href=\"").append(esc(jsonHref)).append("\">JSON</a>");
            }
            h.append("</p>\n");
        }

        h.append("<h1>Backup restore check ")
                .append(badge(r.status().name()))
                .append("</h1>\n<div class=\"muted\">Run <code>")
                .append(esc(r.runId()))
                .append("</code> · started ")
                .append(time(r.startedAt(), ui))
                .append(" · took ")
                .append(esc(duration(r.durationMs())))
                .append("</div>\n");

        if (r.problems() != null && !r.problems().isEmpty()) {
            h.append("<h2>Problems</h2>\n<div class=\"card\"><ul>\n");
            for (String p : r.problems()) {
                h.append("<li>").append(esc(p)).append("</li>\n");
            }
            h.append("</ul></div>\n");
        }

        source(h, r.source(), ui);

        h.append("<h2>Targets</h2>\n");
        if (r.targets() == null || r.targets().isEmpty()) {
            h.append("<p class=\"muted\">No target was restored.</p>\n");
        } else {
            h.append(summary(r.targets()));
            for (TargetReport t : r.targets()) {
                target(h, t);
            }
        }

        h.append("<footer class=\"muted\">Generated by pg-restore-check · finished ")
                .append(time(r.finishedAt(), ui))
                .append(" · <a href=\"")
                .append(HOME_URL)
                .append("\" rel=\"noopener noreferrer\">coderion.pl</a>")
                .append("</footer>\n</main>\n")
                .append(ui ? BrowserTime.tag() : "")
                .append("</body>\n</html>\n");
        return h.toString();
    }

    private static String summary(List<TargetReport> targets) {
        StringBuilder s = new StringBuilder();
        s.append("<table>\n<tr><th>Target</th><th>Image</th><th>Result</th>")
                .append("<th>Restore time</th><th>Failed checks</th></tr>\n");
        for (TargetReport t : targets) {
            s.append("<tr><td>")
                    .append(esc(t.name()))
                    .append("</td><td><code>")
                    .append(esc(t.image()))
                    .append("</code></td><td>")
                    .append(badge(t.ok() ? "OK" : "FAILED"))
                    .append("</td><td class=\"num\">")
                    .append(esc(duration(t.restoreMs())))
                    .append("</td><td class=\"num\">")
                    .append(t.failedChecks())
                    .append("</td></tr>\n");
        }
        return s.append("</table>\n").toString();
    }

    private static void source(StringBuilder h, SourceReport s, boolean ui) {
        h.append("<h2>Backup</h2>\n");
        if (s == null) {
            h.append("<p class=\"muted\">No backup was selected.</p>\n");
            return;
        }
        h.append("<table class=\"grid\">\n");
        row(h, "Source type", s.type());
        row(h, "File", s.file());
        row(h, "Size", s.sizeBytes() == null ? null : size(s.sizeBytes()));
        if (s.lastModified() != null) {
            h.append("<tr><th>Last modified</th><td>")
                    .append(time(s.lastModified(), ui))
                    .append("</td></tr>\n");
        }
        row(
                h,
                "Age",
                s.ageSeconds() == null
                        ? null
                        : duration(s.ageSeconds() * 1000)
                                + (s.maxAgeSeconds() == null
                                        ? ""
                                        : " (max " + duration(s.maxAgeSeconds() * 1000) + ")"));
        row(h, "SHA-256", s.sha256());
        row(h, "Expected SHA-256", s.expectedSha256());
        row(
                h,
                "Checksum verified",
                s.checksumVerified() == null ? null : (s.checksumVerified() ? "yes" : "NO"));
        row(h, "Dump format", s.dumpFormat());
        row(h, "Dumped from server", s.dumpServerVersion());
        row(h, "pg_dump version", s.pgDumpVersion());
        h.append("</table>\n");
    }

    private static void target(StringBuilder h, TargetReport t) {
        h.append("<h2>")
                .append(esc(t.name()))
                .append(" ")
                .append(badge(t.ok() ? "OK" : "FAILED"))
                .append("</h2>\n<table class=\"grid\">\n");
        row(h, "Image", t.image());
        row(h, "Server version", t.serverVersion());
        row(h, "Startup time", t.startupMs() == null ? null : duration(t.startupMs()));
        row(h, "Restore time", t.restoreMs() == null ? null : duration(t.restoreMs()));
        row(h, "Message", t.message());
        h.append("</table>\n");

        if (t.warnings() != null && !t.warnings().isEmpty()) {
            h.append("<div class=\"card\"><strong>Warnings</strong><ul>\n");
            for (String w : t.warnings()) {
                h.append("<li>").append(esc(w)).append("</li>\n");
            }
            h.append("</ul></div>\n");
        }

        List<CheckResult> checks = t.checks();
        if (checks == null || checks.isEmpty()) {
            h.append("<p class=\"muted\">No checks were run.</p>\n");
        } else {
            checks(h, checks);
        }
        tables(h, t.tables());
    }

    /** Collapsed by default: a database can have thousands of tables. */
    private static void tables(StringBuilder h, List<TableCount> tables) {
        if (tables == null || tables.isEmpty()) {
            return;
        }
        long total = 0;
        for (TableCount t : tables) {
            total += t.rows() == null ? 0 : t.rows();
        }
        h.append("<details>\n<summary>Tables (")
                .append(tables.size())
                .append(") · ")
                .append(count(total))
                .append(" rows in total</summary>\n")
                .append("<table>\n<tr><th>Schema</th><th>Table</th><th>Rows</th></tr>\n");
        for (TableCount t : tables) {
            h.append("<tr><td>")
                    .append(esc(t.schema()))
                    .append("</td><td>")
                    .append(esc(t.name()))
                    .append("</td><td class=\"num\">")
                    .append(t.rows() == null ? "n/a" : count(t.rows()))
                    .append("</td></tr>\n");
        }
        h.append("</table>\n<p class=\"muted\">Exact <code>count(*)</code> taken right after the ")
                .append("restore. Partitions are included in their parent table.</p>\n")
                .append("</details>\n");
    }

    private static String count(long n) {
        return String.format(Locale.ROOT, "%,d", n);
    }

    private static void checks(StringBuilder h, List<CheckResult> checks) {
        h.append("<table>\n<tr><th>Check</th><th>Result</th><th>Time</th><th>Details</th></tr>\n");
        for (CheckResult c : checks) {
            String status = c.status() == CheckStatus.PASSED ? "PASSED" : "FAILED";
            h.append("<tr><td>")
                    .append(esc(c.name()))
                    .append("</td><td>")
                    .append(badge(status))
                    .append("</td><td class=\"num\">")
                    .append(c.durationMs())
                    .append(" ms</td><td>")
                    .append(esc(c.message()))
                    .append("</td></tr>\n");
        }
        h.append("</table>\n");
    }

    private static void row(StringBuilder h, String label, String value) {
        if (value == null || value.isBlank()) {
            return;
        }
        h.append("<tr><th>")
                .append(esc(label))
                .append("</th><td>")
                .append(esc(value))
                .append("</td></tr>\n");
    }

    static String badge(String status) {
        return "<span class=\"badge " + status + "\">" + esc(status) + "</span>";
    }

    private static String time(Instant i, boolean ui) {
        return ui ? BrowserTime.element(i) : esc(instant(i));
    }

    static String instant(Instant i) {
        return i == null ? null : TIME.format(i);
    }

    static String duration(Long ms) {
        return ms == null ? "n/a" : duration(ms.longValue());
    }

    static String duration(long ms) {
        if (ms < 1000) {
            return ms + " ms";
        }
        long totalSeconds = ms / 1000;
        long h = totalSeconds / 3600;
        long m = (totalSeconds % 3600) / 60;
        long s = totalSeconds % 60;
        if (h >= 48) {
            return (h / 24) + " d " + (h % 24) + " h";
        }
        if (h > 0) {
            return h + " h " + m + " min";
        }
        if (m > 0) {
            return m + " min " + s + " s";
        }
        return String.format(Locale.ROOT, "%.1f s", ms / 1000.0);
    }

    static String size(long bytes) {
        String[] units = {"B", "KiB", "MiB", "GiB", "TiB"};
        double v = bytes;
        int u = 0;
        while (v >= 1024 && u < units.length - 1) {
            v /= 1024;
            u++;
        }
        return u == 0
                ? bytes + " B"
                : String.format(Locale.ROOT, "%.1f %s (%d bytes)", v, units[u], bytes);
    }

    static String esc(String s) {
        if (s == null) {
            return "";
        }
        StringBuilder b = new StringBuilder(s.length() + 16);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '&' -> b.append("&amp;");
                case '<' -> b.append("&lt;");
                case '>' -> b.append("&gt;");
                case '"' -> b.append("&quot;");
                case '\'' -> b.append("&#39;");
                default -> b.append(c);
            }
        }
        return b.toString();
    }
}
