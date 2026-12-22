package pl.coderion.pgrestorecheck.report;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo;
import com.github.tomakehurst.wiremock.junit5.WireMockTest;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import pl.coderion.pgrestorecheck.check.CheckResult;
import pl.coderion.pgrestorecheck.check.CheckStatus;
import pl.coderion.pgrestorecheck.check.FileHistoryStore;
import pl.coderion.pgrestorecheck.metrics.RestoreCheckMetrics;
import pl.coderion.pgrestorecheck.notify.GoogleChatNotifier;
import pl.coderion.pgrestorecheck.notify.NotificationDispatcher;
import pl.coderion.pgrestorecheck.notify.Notifier;
import pl.coderion.pgrestorecheck.report.RunReport.SourceReport;
import pl.coderion.pgrestorecheck.report.RunReport.TargetReport;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

@WireMockTest
class ReportingTest {

    private static RunReport report(RunStatus status) {
        var checks =
                List.of(
                        new CheckResult("connectivity", CheckStatus.PASSED, 5, "ok"),
                        new CheckResult(
                                "table-rows: patients",
                                status == RunStatus.OK ? CheckStatus.PASSED : CheckStatus.FAILED,
                                12,
                                "3 rows, expected at least 1000"));
        var target =
                new TargetReport(
                        "production",
                        "postgres:16",
                        status == RunStatus.OK,
                        "16.4",
                        3000L,
                        42_000L,
                        "restored",
                        List.of(),
                        checks);
        var source =
                new SourceReport(
                        "local",
                        "db.dump",
                        1234L,
                        Instant.parse("2026-01-01T00:00:00Z"),
                        3600L,
                        93600L,
                        "abc",
                        null,
                        null,
                        "CUSTOM",
                        "16.4",
                        "16.4");
        return new RunReport(
                "r1",
                Instant.parse("2026-01-01T01:00:00Z"),
                Instant.parse("2026-01-01T01:01:00Z"),
                60_000,
                status,
                List.of(),
                source,
                List.of(target));
    }

    @Test
    void writesReportAndLatestCopy(@TempDir Path dir) throws Exception {
        ReportWriter writer = new ReportWriter(dir.resolve("reports"));
        Path file = writer.write(report(RunStatus.OK));

        assertThat(file).exists().hasFileName("report-20260101T010000Z-r1.json");
        String json = Files.readString(dir.resolve("reports/latest.json"));
        assertThat(json)
                .contains("\"status\" : \"OK\"")
                .contains("\"restoreMs\" : 42000")
                .contains("\"name\" : \"table-rows: patients\"")
                .contains("\"sizeBytes\" : 1234");
    }

    @Test
    void historyRoundTripAndCorruptFile(@TempDir Path dir) throws Exception {
        Path f = dir.resolve("history.json");
        FileHistoryStore store = new FileHistoryStore(f);
        assertThat(store.previousRowCounts("production")).isEmpty();
        assertThat(store.lastSuccess()).isNull();

        store.recordSuccess(
                Instant.parse("2026-02-02T00:00:00Z"),
                Map.of("production", Map.of("patients", 1500L)));
        store.recordSuccess(
                Instant.parse("2026-02-03T00:00:00Z"),
                Map.of("candidate", Map.of("patients", 1400L)));

        assertThat(store.previousRowCounts("production")).containsEntry("patients", 1500L);
        assertThat(store.previousRowCounts("candidate")).containsEntry("patients", 1400L);
        assertThat(store.lastSuccess()).isEqualTo(Instant.parse("2026-02-03T00:00:00Z"));

        Files.writeString(f, "{ not json");
        assertThat(new FileHistoryStore(f).previousRowCounts("production")).isEmpty();
    }

    @Test
    void metricsDescribeTheLastRun() {
        var registry = new SimpleMeterRegistry();
        var metrics = new RestoreCheckMetrics(registry);
        assertThat(registry.get("pg.restore.check.last.status").gauge().value()).isEqualTo(-1);

        metrics.record(report(RunStatus.OK));
        assertThat(registry.get("pg.restore.check.last.status").gauge().value()).isEqualTo(1);
        assertThat(registry.get("pg.restore.check.last.success.timestamp.seconds").gauge().value())
                .isEqualTo(Instant.parse("2026-01-01T01:01:00Z").getEpochSecond());
        assertThat(registry.get("pg.restore.check.backup.age.seconds").gauge().value())
                .isEqualTo(3600);
        assertThat(registry.get("pg.restore.check.backup.size.bytes").gauge().value())
                .isEqualTo(1234);
        assertThat(
                        registry.get("pg.restore.check.restore.duration.seconds")
                                .tag("target", "production")
                                .gauge()
                                .value())
                .isEqualTo(42);

        metrics.record(report(RunStatus.FAILED));
        assertThat(registry.get("pg.restore.check.last.status").gauge().value()).isEqualTo(0);
        assertThat(
                        registry.get("pg.restore.check.failed.checks")
                                .tag("target", "production")
                                .gauge()
                                .value())
                .isEqualTo(1);
        assertThat(registry.get("pg.restore.check.failed.checks.total.count").gauge().value())
                .isEqualTo(1);
        // the success timestamp is not overwritten by a failure
        assertThat(registry.get("pg.restore.check.last.success.timestamp.seconds").gauge().value())
                .isEqualTo(Instant.parse("2026-01-01T01:01:00Z").getEpochSecond());
    }

    private static RunReport reportWithTables(List<RunReport.TableCount> tables) {
        var base = report(RunStatus.OK);
        var t = base.targets().get(0);
        var target =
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
                        tables);
        return new RunReport(
                base.runId(),
                base.startedAt(),
                base.finishedAt(),
                base.durationMs(),
                base.status(),
                base.problems(),
                base.source(),
                List.of(target));
    }

    private static double tableRows(SimpleMeterRegistry registry, String table) {
        return registry.get("pg.restore.check.table.rows")
                .tag("target", "production")
                .tag("table", table)
                .gauge()
                .value();
    }

    @Test
    void exposesRowCountsOnlyForTheConfiguredTables() {
        var registry = new SimpleMeterRegistry();
        // a bare name means the public schema; "reports.daily" does not exist in the report
        var metrics =
                new RestoreCheckMetrics(
                        registry, List.of("patients", "audit.log", "reports.daily"));

        metrics.record(
                reportWithTables(
                        List.of(
                                new RunReport.TableCount("public", "patients", 1200L),
                                new RunReport.TableCount("public", "visits", 3000L),
                                new RunReport.TableCount("audit", "log", 77L))));

        assertThat(tableRows(registry, "public.patients")).isEqualTo(1200);
        assertThat(tableRows(registry, "audit.log")).isEqualTo(77);
        assertThat(tableRows(registry, "reports.daily")).isEqualTo(-1);
        // tables outside the list are not exposed: no label explosion
        assertThat(
                        registry.find("pg.restore.check.table.rows")
                                .tag("table", "public.visits")
                                .gauge())
                .isNull();

        // a later run updates the same series
        metrics.record(
                reportWithTables(List.of(new RunReport.TableCount("public", "patients", 1300L))));
        assertThat(tableRows(registry, "public.patients")).isEqualTo(1300);
        assertThat(tableRows(registry, "audit.log")).isEqualTo(-1);

        // a target without a table list (restore failed) keeps the last known values
        metrics.record(report(RunStatus.FAILED));
        assertThat(tableRows(registry, "public.patients")).isEqualTo(1300);
    }

    @Test
    void exposesNoTableMetricsByDefault() {
        var registry = new SimpleMeterRegistry();
        new RestoreCheckMetrics(registry)
                .record(
                        reportWithTables(
                                List.of(new RunReport.TableCount("public", "patients", 1L))));
        assertThat(registry.find("pg.restore.check.table.rows").gauges()).isEmpty();
    }

    @Test
    void dispatcherNotifiesFailuresAlwaysAndSuccessOnlyWhenAsked() {
        List<RunStatus> sent = new ArrayList<>();
        Notifier n =
                new Notifier() {
                    public String name() {
                        return "t";
                    }

                    public void notify(RunReport r) {
                        sent.add(r.status());
                    }
                };
        var quiet = new NotificationDispatcher(List.of(n), false);
        quiet.dispatch(report(RunStatus.OK));
        quiet.dispatch(report(RunStatus.FAILED));
        assertThat(sent).containsExactly(RunStatus.FAILED);

        sent.clear();
        new NotificationDispatcher(List.of(n), true).dispatch(report(RunStatus.OK));
        assertThat(sent).containsExactly(RunStatus.OK);
    }

    @Test
    void googleChatNotifierPostsTextAndSurvivesErrors(WireMockRuntimeInfo wm) throws Exception {
        wm.getWireMock()
                .register(post(urlPathEqualTo("/hook")).willReturn(aResponse().withStatus(200)));
        String url = "http://localhost:" + wm.getHttpPort() + "/hook?key=K&token=SECRETTOKEN";
        var notifier = new GoogleChatNotifier("GCHAT", name -> url);

        notifier.notify(report(RunStatus.FAILED));

        wm.getWireMock()
                .verifyThat(
                        postRequestedFor(urlPathEqualTo("/hook"))
                                .withRequestBody(containing("pg-restore-check: FAILED"))
                                .withRequestBody(containing("table-rows: patients")));

        wm.getWireMock()
                .register(post(urlPathEqualTo("/bad")).willReturn(aResponse().withStatus(500)));
        new GoogleChatNotifier("GCHAT", name -> "http://localhost:" + wm.getHttpPort() + "/bad")
                .notify(report(RunStatus.FAILED)); // must not throw

        new GoogleChatNotifier("GCHAT", name -> null)
                .notify(report(RunStatus.FAILED)); // unset variable: skipped
    }
}
