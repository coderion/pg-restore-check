package pl.coderion.pgrestorecheck.app;

import java.io.EOFException;
import java.sql.Connection;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.zip.ZipException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import pl.coderion.pgrestorecheck.check.Check;
import pl.coderion.pgrestorecheck.check.CheckContext;
import pl.coderion.pgrestorecheck.check.CheckResult;
import pl.coderion.pgrestorecheck.check.CheckRunner;
import pl.coderion.pgrestorecheck.check.CheckStatus;
import pl.coderion.pgrestorecheck.check.HistoryStore;
import pl.coderion.pgrestorecheck.check.RestoredContents;
import pl.coderion.pgrestorecheck.config.RestoreCheckProperties;
import pl.coderion.pgrestorecheck.config.RestoreCheckProperties.Target;
import pl.coderion.pgrestorecheck.metrics.RestoreCheckMetrics;
import pl.coderion.pgrestorecheck.notify.NotificationDispatcher;
import pl.coderion.pgrestorecheck.report.ReportWriter;
import pl.coderion.pgrestorecheck.report.RunReport;
import pl.coderion.pgrestorecheck.report.RunReport.SourceReport;
import pl.coderion.pgrestorecheck.report.RunReport.TargetReport;
import pl.coderion.pgrestorecheck.report.RunStatus;
import pl.coderion.pgrestorecheck.restore.DatabaseRestorer;
import pl.coderion.pgrestorecheck.restore.DumpCompleteness;
import pl.coderion.pgrestorecheck.restore.DumpHeaderReader;
import pl.coderion.pgrestorecheck.restore.DumpInfo;
import pl.coderion.pgrestorecheck.restore.GzipDump;
import pl.coderion.pgrestorecheck.restore.RestoreException;
import pl.coderion.pgrestorecheck.restore.RestoredDatabase;
import pl.coderion.pgrestorecheck.source.BackupHandle;
import pl.coderion.pgrestorecheck.source.BackupMetadata;
import pl.coderion.pgrestorecheck.source.BackupSource;
import pl.coderion.pgrestorecheck.source.BackupSourceException;
import pl.coderion.pgrestorecheck.source.BackupSourceFactory;
import pl.coderion.pgrestorecheck.source.ChecksumVerifier;
import pl.coderion.pgrestorecheck.util.TempFiles;

/**
 * Orchestrates one verification: fetch the newest backup, verify checksum and age, restore it into
 * every target version, run the checks, then report, publish metrics and notify. Temporary files
 * and containers are removed in {@code finally} blocks, so they disappear even when something
 * fails.
 */
public class RestoreCheckService {

    private static final Logger log = LoggerFactory.getLogger(RestoreCheckService.class);

    private final RestoreCheckProperties props;
    private final BackupSourceFactory sourceFactory;
    private final DatabaseRestorer restorer;
    private final CheckRunner checkRunner;
    private final HistoryStore history;
    private final ReportWriter reportWriter;
    private final RestoreCheckMetrics metrics;
    private final NotificationDispatcher notifications;
    private final Clock clock;

    public RestoreCheckService(
            RestoreCheckProperties props,
            BackupSourceFactory sourceFactory,
            DatabaseRestorer restorer,
            CheckRunner checkRunner,
            HistoryStore history,
            ReportWriter reportWriter,
            RestoreCheckMetrics metrics,
            NotificationDispatcher notifications,
            Clock clock) {
        this.props = props;
        this.sourceFactory = sourceFactory;
        this.restorer = restorer;
        this.checkRunner = checkRunner;
        this.history = history;
        this.reportWriter = reportWriter;
        this.metrics = metrics;
        this.notifications = notifications;
        this.clock = clock;
    }

    /** Runs one full verification. Runs never overlap. */
    public synchronized RunReport run() {
        String runId = UUID.randomUUID().toString().substring(0, 8);
        Instant started = clock.instant();
        log.info("Starting restore check {}", runId);

        List<String> problems = new ArrayList<>();
        List<TargetReport> targets = new ArrayList<>();
        SourceReport sourceReport = null;
        RunStatus status;
        Map<String, Map<String, Long>> rowCounts = new HashMap<>();

        try {
            List<Check> checks;
            try {
                checks = checkRunner.build(props.checks());
                restorer.preflight();
            } catch (DatabaseRestorer.EnvironmentException | IllegalArgumentException e) {
                problems.add(e.getMessage());
                return finish(runId, started, RunStatus.ERROR, problems, null, targets, rowCounts);
            }
            restorer.cleanupStale();
            TempFiles.purgeStale(sourceFactory.workDir(), props.docker().staleContainerAge());

            BackupSource source = sourceFactory.create();
            BackupHandle backup;
            try {
                backup = source.fetch();
            } catch (BackupSourceException e) {
                problems.add("Backup could not be obtained: " + e.getMessage());
                return finish(runId, started, RunStatus.FAILED, problems, null, targets, rowCounts);
            }

            GzipDump unpacked = null;
            try (backup) {
                BackupMetadata md = backup.metadata();
                String sha = ChecksumVerifier.sha256(backup.file());
                Boolean verified = null;
                if (md.expectedSha256() != null) {
                    verified = sha.equalsIgnoreCase(md.expectedSha256());
                    if (!verified) {
                        problems.add(
                                "Checksum mismatch: SHA-256 of the backup is "
                                        + sha
                                        + ", expected "
                                        + md.expectedSha256());
                    }
                }
                Long ageSeconds =
                        md.lastModified() == null
                                ? null
                                : Duration.between(md.lastModified(), clock.instant()).toSeconds();
                var maxAge = props.source().maxAge();
                if (maxAge != null) {
                    if (ageSeconds == null) {
                        problems.add(
                                "Backup date could not be determined, so max-age cannot be verified");
                    } else if (ageSeconds > maxAge.toSeconds()) {
                        problems.add(
                                "Backup is too old: "
                                        + Duration.ofSeconds(ageSeconds)
                                        + " (max-age is "
                                        + maxAge
                                        + ")");
                    }
                }
                // a physical backup is unpacked inside the container, compressed or not
                DumpInfo dump =
                        props.source().physical() == null
                                ? DumpHeaderReader.read(backup.file())
                                : new DumpInfo(DumpInfo.Format.PHYSICAL, null, null, null);
                boolean gzip = dump.format() == DumpInfo.Format.GZIP;
                boolean restorable = !Boolean.FALSE.equals(verified);
                BackupHandle restoreFrom = backup;
                if (gzip && restorable) {
                    try {
                        unpacked = GzipDump.unpack(backup.file(), sourceFactory.workDir());
                        dump = DumpHeaderReader.read(unpacked.file());
                        restoreFrom = new BackupHandle(unpacked.file(), md, null);
                        log.info("Backup {} unpacked from gzip", md.name());
                    } catch (ZipException | EOFException e) {
                        restorable = false;
                        problems.add(
                                "Backup could not be unpacked, the gzip data is damaged: "
                                        + e.getMessage());
                    }
                }
                if (restorable) {
                    String truncation =
                            DumpCompleteness.findTruncation(restoreFrom.file(), dump.format());
                    if (truncation != null) {
                        restorable = false;
                        problems.add("Backup is incomplete: " + truncation);
                    }
                }
                String format = dump.format().name();
                if (gzip && dump.format() != DumpInfo.Format.GZIP) {
                    format += " (gzip)";
                }
                sourceReport =
                        new SourceReport(
                                source.type(),
                                md.name(),
                                md.sizeBytes(),
                                md.lastModified(),
                                ageSeconds,
                                maxAge == null ? null : maxAge.toSeconds(),
                                sha,
                                md.expectedSha256(),
                                verified,
                                format,
                                dump.sourceVersion(),
                                dump.pgDumpVersion());

                if (Boolean.FALSE.equals(verified)) {
                    log.error("Checksum mismatch, the backup is not restored");
                } else if (restorable) {
                    for (Target target : props.targets()) {
                        targets.add(runTarget(target, restoreFrom, dump, checks, runId, rowCounts));
                    }
                }
            } finally {
                if (unpacked != null) {
                    unpacked.close();
                }
            }
            boolean allOk =
                    problems.isEmpty()
                            && !targets.isEmpty()
                            && targets.stream().allMatch(TargetReport::ok);
            status = allOk ? RunStatus.OK : RunStatus.FAILED;
        } catch (Exception e) {
            log.error("Unexpected error", e);
            problems.add(
                    "Unexpected error: " + e.getClass().getSimpleName() + ": " + e.getMessage());
            status = RunStatus.ERROR;
        }
        return finish(runId, started, status, problems, sourceReport, targets, rowCounts);
    }

    private TargetReport runTarget(
            Target target,
            BackupHandle backup,
            DumpInfo dump,
            List<Check> checks,
            String runId,
            Map<String, Map<String, Long>> rowCounts) {
        log.info("Restoring into target '{}' ({})", target.name(), target.image());
        try (RestoredDatabase db = restorer.restore(target, backup, dump, runId)) {
            log.info("Restored in {} ms; running {} checks", db.restoreMillis(), checks.size());
            List<CheckResult> results;
            RestoredContents contents;
            try (Connection conn = db.connect()) {
                CheckContext ctx =
                        new CheckContext(
                                conn,
                                target.name(),
                                history.previousRowCounts(target.name()),
                                props.docker().checkTimeout());
                results = new ArrayList<>(checkRunner.run(checks, ctx));
                rowCounts.put(target.name(), ctx.observedRowCounts());
                contents =
                        RestoredContents.inspect(
                                conn,
                                db::connectTo,
                                props.docker().checkTimeout(),
                                props.allowEmpty());
            }
            results.add(contents.check());
            if (contents.check().status() == CheckStatus.FAILED) {
                log.error("Target '{}': {}", target.name(), contents.check().message());
            }
            List<String> warnings = new ArrayList<>(db.warnings());
            if (contents.warning() != null) {
                log.warn("Target '{}': {}", target.name(), contents.warning());
                warnings.add(contents.warning());
            }
            boolean ok = results.stream().allMatch(r -> r.status() == CheckStatus.PASSED);
            return new TargetReport(
                    target.name(),
                    target.image(),
                    ok,
                    db.serverVersion(),
                    db.startupMillis(),
                    db.restoreMillis(),
                    ok ? "restored and verified" : "restored, but checks failed",
                    warnings,
                    results,
                    contents.tables());
        } catch (RestoreException e) {
            log.error("Restore into '{}' failed: {}", target.name(), e.getMessage());
            return new TargetReport(
                    target.name(),
                    target.image(),
                    false,
                    e.serverVersion(),
                    null,
                    e.restoreMillis() > 0 ? e.restoreMillis() : null,
                    e.getMessage(),
                    e.warnings(),
                    List.of());
        } catch (Exception e) {
            log.error("Target '{}' failed", target.name(), e);
            return new TargetReport(
                    target.name(),
                    target.image(),
                    false,
                    null,
                    null,
                    null,
                    e.getClass().getSimpleName() + ": " + e.getMessage(),
                    List.of(),
                    List.of());
        }
    }

    private RunReport finish(
            String runId,
            Instant started,
            RunStatus status,
            List<String> problems,
            SourceReport source,
            List<TargetReport> targets,
            Map<String, Map<String, Long>> rowCounts) {
        Instant finished = clock.instant();
        RunReport report =
                new RunReport(
                        runId,
                        started,
                        finished,
                        Duration.between(started, finished).toMillis(),
                        status,
                        List.copyOf(problems),
                        source,
                        List.copyOf(targets));
        if (status == RunStatus.OK) {
            history.recordSuccess(finished, rowCounts);
        }
        var file = reportWriter.write(report);
        metrics.record(report);
        notifications.dispatch(report);
        log.info(
                "Restore check {} finished with status {}{}",
                runId,
                status,
                file == null ? "" : " (report: " + file + ")");
        return report;
    }
}
