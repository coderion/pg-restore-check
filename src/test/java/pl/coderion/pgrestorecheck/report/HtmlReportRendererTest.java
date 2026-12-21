package pl.coderion.pgrestorecheck.report;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import pl.coderion.pgrestorecheck.check.CheckResult;
import pl.coderion.pgrestorecheck.check.CheckStatus;
import pl.coderion.pgrestorecheck.report.RunReport.SourceReport;
import pl.coderion.pgrestorecheck.report.RunReport.TableCount;
import pl.coderion.pgrestorecheck.report.RunReport.TargetReport;

import static org.assertj.core.api.Assertions.assertThat;

class HtmlReportRendererTest {

    private static RunReport report(RunStatus status, String checkMessage) {
        boolean ok = status == RunStatus.OK;
        var checks =
                List.of(
                        new CheckResult("connectivity", CheckStatus.PASSED, 5, "ok"),
                        new CheckResult(
                                "table-rows: patients",
                                ok ? CheckStatus.PASSED : CheckStatus.FAILED,
                                12,
                                checkMessage));
        var target =
                new TargetReport(
                        "production",
                        "postgres:16.4",
                        ok,
                        "16.4",
                        3000L,
                        42_000L,
                        ok ? "restored" : "1 check failed",
                        List.of("dump comes from a newer major version"),
                        checks);
        var source =
                new SourceReport(
                        "local",
                        "db.dump",
                        1_234_567L,
                        Instant.parse("2026-01-01T00:00:00Z"),
                        3600L,
                        93600L,
                        "abc123",
                        null,
                        true,
                        "CUSTOM",
                        "16.4",
                        "16.4");
        return new RunReport(
                "r1",
                Instant.parse("2026-01-01T01:00:00Z"),
                Instant.parse("2026-01-01T01:01:00Z"),
                60_000,
                status,
                ok ? List.of() : List.of("Something is wrong"),
                source,
                List.of(target));
    }

    @Test
    void rendersStatusSourceTargetsAndChecks() {
        String html = HtmlReportRenderer.render(report(RunStatus.FAILED, "3 rows, expected 1000"));

        assertThat(html)
                .startsWith("<!DOCTYPE html>")
                .contains("<span class=\"badge FAILED\">FAILED</span>")
                .contains("Something is wrong")
                .contains("db.dump")
                .contains("1.2 MiB (1234567 bytes)")
                .contains("1 h 0 min (max 26 h 0 min)")
                .contains("postgres:16.4")
                .contains("42.0 s")
                .contains("table-rows: patients")
                .contains("3 rows, expected 1000")
                .contains("dump comes from a newer major version")
                .contains("Content-Security-Policy")
                .doesNotContain("<script")
                .doesNotContain("http://")
                .doesNotContain("src=")
                .doesNotContain("@import");
    }

    @Test
    void footerHasOneDiscreetLinkToCoderionAndNothingElseExternal() {
        String html = HtmlReportRenderer.render(report(RunStatus.OK, "ok"));

        assertThat(html)
                .contains(
                        "<a href=\"https://www.coderion.pl\" rel=\"noopener noreferrer\">"
                                + "coderion.pl</a></footer>");
        assertThat(html.split("https://", -1)).hasSize(2); // the single href above
    }

    @Test
    void tableListIsACollapsedDetailsSectionWithEscapedNamesAndTotals() {
        RunReport base = report(RunStatus.OK, "ok");
        TargetReport t = base.targets().get(0);
        var withTables =
                new TargetReport(
                        t.name(),
                        t.image(),
                        t.ok(),
                        t.serverVersion(),
                        t.startupMs(),
                        t.restoreMs(),
                        t.message(),
                        t.warnings(),
                        t.checks(),
                        List.of(
                                new TableCount("public", "patients", 1_500L),
                                new TableCount("public", "visits", 2_000_000L),
                                new TableCount("app", "<b>evil</b>", null)));
        var r =
                new RunReport(
                        base.runId(),
                        base.startedAt(),
                        base.finishedAt(),
                        base.durationMs(),
                        base.status(),
                        base.problems(),
                        base.source(),
                        List.of(withTables));

        String html = HtmlReportRenderer.render(r);

        assertThat(html)
                .contains("<details>\n<summary>Tables (3) · 2,001,500 rows in total</summary>")
                .doesNotContain("<details open")
                .contains("<td>patients</td><td class=\"num\">1,500</td>")
                .contains("<td>visits</td><td class=\"num\">2,000,000</td>")
                .contains("<td>&lt;b&gt;evil&lt;/b&gt;</td><td class=\"num\">n/a</td>")
                .doesNotContain("<b>evil</b>");
    }

    @Test
    void noTableListMeansNoDetailsSection() {
        assertThat(HtmlReportRenderer.render(report(RunStatus.OK, "ok")))
                .doesNotContain("<details");
    }

    @Test
    void okRunShowsOkBadgeAndNoProblemsSection() {
        String html = HtmlReportRenderer.render(report(RunStatus.OK, "1500 rows"));

        assertThat(html)
                .contains("<span class=\"badge OK\">OK</span>")
                .doesNotContain("<h2>Problems</h2>");
    }

    @Test
    void escapesEverythingThatComesFromTheRun() {
        String evil = "<script>alert('x')</script> & \"quoted\"";
        String html = HtmlReportRenderer.render(report(RunStatus.FAILED, evil));

        assertThat(html)
                .doesNotContain("<script>alert")
                .contains(
                        "&lt;script&gt;alert(&#39;x&#39;)&lt;/script&gt; &amp; &quot;quoted&quot;");
    }

    @Test
    void toleratesMissingSourceAndTargets() {
        var r =
                new RunReport(
                        "r2",
                        Instant.parse("2026-01-01T01:00:00Z"),
                        Instant.parse("2026-01-01T01:00:01Z"),
                        1000,
                        RunStatus.ERROR,
                        List.of("Docker is not available"),
                        null,
                        List.of());

        assertThat(HtmlReportRenderer.render(r))
                .contains("<span class=\"badge ERROR\">ERROR</span>")
                .contains("Docker is not available")
                .contains("No backup was selected.")
                .contains("No target was restored.");
    }

    @Test
    void writerCreatesHtmlTwinAndLatestHtml(@TempDir Path dir) throws Exception {
        Path json = new ReportWriter(dir.resolve("reports")).write(report(RunStatus.OK, "ok"));

        assertThat(json).hasFileName("report-20260101T010000Z-r1.json");
        assertThat(dir.resolve("reports/report-20260101T010000Z-r1.html")).exists();
        assertThat(Files.readString(dir.resolve("reports/latest.html")))
                .contains("<span class=\"badge OK\">OK</span>");
        assertThat(dir.resolve("reports/latest.json")).exists();
    }
}
