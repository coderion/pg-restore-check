package pl.coderion.pgrestorecheck.report;

import java.time.Instant;
import java.util.List;

import pl.coderion.pgrestorecheck.check.CheckResult;
import pl.coderion.pgrestorecheck.check.CheckStatus;
import pl.coderion.pgrestorecheck.report.RunReport.SourceReport;
import pl.coderion.pgrestorecheck.report.RunReport.TargetReport;

/** Builds reports for tests. */
public final class ReportFixtures {

    private ReportFixtures() {}

    public static RunReport report(String runId, Instant startedAt, RunStatus status) {
        return report(runId, startedAt, status, "db.dump", "restored");
    }

    public static RunReport report(
            String runId, Instant startedAt, RunStatus status, String backupFile, String message) {
        boolean ok = status == RunStatus.OK;
        var checks =
                List.of(
                        new CheckResult("connectivity", CheckStatus.PASSED, 5, "ok"),
                        new CheckResult(
                                "table-rows: patients",
                                ok ? CheckStatus.PASSED : CheckStatus.FAILED,
                                12,
                                ok ? "1200 rows" : "3 rows, expected at least 1000"));
        var target =
                new TargetReport(
                        "production",
                        "postgres:16",
                        ok,
                        "16.4",
                        3000L,
                        42_000L,
                        message,
                        List.of(),
                        checks);
        var source =
                new SourceReport(
                        "local",
                        backupFile,
                        1234L,
                        startedAt.minusSeconds(3600),
                        3600L,
                        93600L,
                        "abc",
                        null,
                        null,
                        "CUSTOM",
                        "16.4",
                        "16.4");
        return new RunReport(
                runId,
                startedAt,
                startedAt.plusSeconds(45),
                45_000,
                status,
                ok ? List.of() : List.of("Restore failed: " + message),
                source,
                List.of(target));
    }
}
