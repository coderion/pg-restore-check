package pl.coderion.pgrestorecheck.report;

import java.time.Instant;
import java.util.List;

import pl.coderion.pgrestorecheck.check.CheckResult;
import pl.coderion.pgrestorecheck.check.CheckStatus;

/** The JSON document written for every run. */
public record RunReport(
        String runId,
        Instant startedAt,
        Instant finishedAt,
        long durationMs,
        RunStatus status,
        List<String> problems,
        SourceReport source,
        List<TargetReport> targets) {

    /** Description of the selected backup. */
    public record SourceReport(
            String type,
            String file,
            Long sizeBytes,
            Instant lastModified,
            Long ageSeconds,
            Long maxAgeSeconds,
            String sha256,
            String expectedSha256,
            Boolean checksumVerified,
            String dumpFormat,
            String dumpServerVersion,
            String pgDumpVersion) {
    }

    /** Result for one target Postgres version. */
    public record TargetReport(
            String name,
            String image,
            boolean ok,
            String serverVersion,
            Long startupMs,
            Long restoreMs,
            String message,
            List<String> warnings,
            List<CheckResult> checks) {

        public long failedChecks() {
            return checks.stream().filter(c -> c.status() == CheckStatus.FAILED).count();
        }
    }

    public long failedChecks() {
        return targets.stream().mapToLong(TargetReport::failedChecks).sum();
    }
}
