package pl.coderion.pgrestorecheck.metrics;

import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tags;

import pl.coderion.pgrestorecheck.report.RunReport;
import pl.coderion.pgrestorecheck.report.RunReport.TargetReport;
import pl.coderion.pgrestorecheck.report.RunStatus;

/**
 * Micrometer gauges describing the last run; exposed at {@code /actuator/prometheus} in scheduled
 * mode. Prometheus names: {@code pg_restore_check_last_status}, {@code
 * pg_restore_check_last_success_timestamp_seconds}, {@code pg_restore_check_backup_age_seconds},
 * {@code pg_restore_check_backup_size_bytes}, {@code
 * pg_restore_check_restore_duration_seconds{target}}, {@code
 * pg_restore_check_failed_checks{target}}, {@code pg_restore_check_failed_checks_total_count} and,
 * for the configured tables, {@code pg_restore_check_table_rows{target,table}}.
 */
public class RestoreCheckMetrics {

    private final MeterRegistry registry;
    private final AtomicLong lastStatus = new AtomicLong(-1);
    private final AtomicLong lastRunTimestamp = new AtomicLong();
    private final AtomicLong lastSuccessTimestamp = new AtomicLong();
    private final AtomicLong backupAge = new AtomicLong(-1);
    private final AtomicLong backupSize = new AtomicLong(-1);
    private final AtomicLong failedChecksTotal = new AtomicLong();
    private final Map<String, AtomicLong> restoreSeconds = new ConcurrentHashMap<>();
    private final Map<String, AtomicLong> failedByTarget = new ConcurrentHashMap<>();
    private final Map<String, AtomicLong> tableRows = new ConcurrentHashMap<>();
    private final Set<String> trackedTables;

    public RestoreCheckMetrics(MeterRegistry registry) {
        this(registry, List.of());
    }

    /**
     * @param trackedTables tables ({@code schema.table}, a bare name means {@code public}) whose
     *     row count is exposed as {@code pg_restore_check_table_rows{target,table}}
     */
    public RestoreCheckMetrics(MeterRegistry registry, List<String> trackedTables) {
        this.registry = registry;
        this.trackedTables =
                trackedTables.stream()
                        .map(String::trim)
                        .filter(t -> !t.isEmpty())
                        .map(t -> t.contains(".") ? t : "public." + t)
                        .collect(Collectors.toCollection(LinkedHashSet::new));
        gauge(
                "pg.restore.check.last.status",
                "1 if the last check succeeded, 0 if it failed, -1 before the first run",
                lastStatus);
        gauge(
                "pg.restore.check.last.run.timestamp.seconds",
                "Unix time of the last completed run",
                lastRunTimestamp);
        gauge(
                "pg.restore.check.last.success.timestamp.seconds",
                "Unix time of the last successful run",
                lastSuccessTimestamp);
        gauge(
                "pg.restore.check.backup.age.seconds",
                "Age of the backup used by the last run",
                backupAge);
        gauge(
                "pg.restore.check.backup.size.bytes",
                "Size of the backup used by the last run",
                backupSize);
        gauge(
                "pg.restore.check.failed.checks.total.count",
                "Failed checks in the last run, all targets",
                failedChecksTotal);
    }

    /**
     * Restores the success timestamp after a restart so that "no success for N days" alerts stay
     * accurate.
     */
    public void seedLastSuccess(Instant at) {
        if (at != null && lastSuccessTimestamp.get() == 0) {
            lastSuccessTimestamp.set(at.getEpochSecond());
        }
    }

    public void record(RunReport report) {
        lastStatus.set(report.status() == RunStatus.OK ? 1 : 0);
        lastRunTimestamp.set(report.finishedAt().getEpochSecond());
        if (report.status() == RunStatus.OK) {
            lastSuccessTimestamp.set(report.finishedAt().getEpochSecond());
        }
        var src = report.source();
        backupAge.set(src != null && src.ageSeconds() != null ? src.ageSeconds() : -1);
        backupSize.set(src != null && src.sizeBytes() != null ? src.sizeBytes() : -1);
        failedChecksTotal.set(report.failedChecks());
        for (TargetReport t : report.targets()) {
            holder(
                            restoreSeconds,
                            "pg.restore.check.restore.duration.seconds",
                            "Time to restore into the target",
                            t.name())
                    .set(t.restoreMs() == null ? -1 : t.restoreMs() / 1000);
            holder(
                            failedByTarget,
                            "pg.restore.check.failed.checks",
                            "Failed checks per target",
                            t.name())
                    .set(t.failedChecks());
            recordTableRows(t);
        }
    }

    /**
     * Row counts of the configured tables. A target with an empty table list (its restore failed)
     * keeps the previous values; a configured table missing from a non-empty list is reported as
     * -1.
     */
    private void recordTableRows(TargetReport t) {
        if (trackedTables.isEmpty() || t.tables() == null || t.tables().isEmpty()) {
            return;
        }
        Map<String, Long> rows = new HashMap<>();
        for (var c : t.tables()) {
            rows.put(c.schema() + "." + c.name(), c.rows());
        }
        for (String table : trackedTables) {
            Long count = rows.get(table);
            tableRows
                    .computeIfAbsent(
                            t.name() + "|" + table,
                            k -> {
                                AtomicLong v = new AtomicLong(-1);
                                Gauge.builder(
                                                "pg.restore.check.table.rows",
                                                v,
                                                AtomicLong::doubleValue)
                                        .description("Rows in a table of the restored backup")
                                        .tags(Tags.of("target", t.name(), "table", table))
                                        .register(registry);
                                return v;
                            })
                    .set(count == null ? -1 : count);
        }
    }

    private AtomicLong holder(
            Map<String, AtomicLong> map, String name, String description, String target) {
        return map.computeIfAbsent(
                target,
                k -> {
                    AtomicLong v = new AtomicLong(-1);
                    Gauge.builder(name, v, AtomicLong::doubleValue)
                            .description(description)
                            .tags(Tags.of("target", k))
                            .register(registry);
                    return v;
                });
    }

    private void gauge(String name, String description, AtomicLong value) {
        Gauge.builder(name, value, AtomicLong::doubleValue)
                .description(description)
                .register(registry);
    }
}
