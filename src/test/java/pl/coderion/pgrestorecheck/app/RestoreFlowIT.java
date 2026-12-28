package pl.coderion.pgrestorecheck.app;

import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileTime;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import java.util.zip.GZIPOutputStream;

import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.api.async.ResultCallback;
import com.github.dockerjava.api.command.InspectContainerResponse;
import com.github.dockerjava.api.model.Frame;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.images.builder.ImageFromDockerfile;
import org.testcontainers.postgresql.PostgreSQLContainer;

import pl.coderion.pgrestorecheck.TestConfig;
import pl.coderion.pgrestorecheck.check.BuiltInCheckProvider;
import pl.coderion.pgrestorecheck.check.CheckRunner;
import pl.coderion.pgrestorecheck.check.CheckStatus;
import pl.coderion.pgrestorecheck.check.FileHistoryStore;
import pl.coderion.pgrestorecheck.check.TableInventory;
import pl.coderion.pgrestorecheck.config.RestoreCheckProperties;
import pl.coderion.pgrestorecheck.metrics.RestoreCheckMetrics;
import pl.coderion.pgrestorecheck.notify.NotificationDispatcher;
import pl.coderion.pgrestorecheck.report.ReportWriter;
import pl.coderion.pgrestorecheck.report.RunReport;
import pl.coderion.pgrestorecheck.report.RunStatus;
import pl.coderion.pgrestorecheck.restore.DockerClientFactory;
import pl.coderion.pgrestorecheck.restore.DockerDatabaseRestorer;
import pl.coderion.pgrestorecheck.restore.DumpHeaderReader;
import pl.coderion.pgrestorecheck.source.BackupHandle;
import pl.coderion.pgrestorecheck.source.BackupSourceFactory;
import pl.coderion.pgrestorecheck.source.ChecksumVerifier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * End-to-end tests with real Postgres containers: a fixture database is dumped with {@code pg_dump}
 * and the whole tool is run against the dump. Also verifies that containers, volumes and temporary
 * files do not survive a run.
 */
class RestoreFlowIT {

    static final String PG16 = "postgres:16-alpine";
    static final String PG17 = "postgres:17-alpine";

    static PostgreSQLContainer source16;
    static PostgreSQLContainer source17;
    static DockerClient docker;

    @TempDir Path tmp;
    Path backups;
    Path work;
    Path reports;
    FileHistoryStore history;

    @BeforeAll
    static void startSources() throws Exception {
        source16 = new PostgreSQLContainer(PG16).withDatabaseName("appdb");
        source17 = new PostgreSQLContainer(PG17).withDatabaseName("appdb");
        source16.start();
        source17.start();
        for (PostgreSQLContainer c : List.of(source16, source17)) {
            try (Connection conn =
                            DriverManager.getConnection(
                                    c.getJdbcUrl(), c.getUsername(), c.getPassword());
                    Statement st = conn.createStatement()) {
                st.execute("create extension pgcrypto");
                st.execute("create table patients (id serial primary key, name text not null)");
                st.execute(
                        "create table visits (id serial primary key, "
                                + "patient_id int not null references patients(id), visited_at timestamptz not null)");
                st.execute("create index idx_visits_patient on visits(patient_id)");
                st.execute(
                        "insert into patients(name) select 'Patient ' || g from generate_series(1, 1500) g");
                st.execute(
                        "insert into visits(patient_id, visited_at) "
                                + "select 1 + g % 1500, now() - (g || ' minutes')::interval from generate_series(1, 3000) g");
            }
        }
        docker =
                DockerClientFactory.create(
                        TestConfig.bind(Map.of("pg-restore-check.mode", "run-once")));
    }

    @AfterAll
    static void stopSources() throws Exception {
        source16.stop();
        source17.stop();
        docker.close();
    }

    @BeforeEach
    void dirs() throws Exception {
        backups = Files.createDirectories(tmp.resolve("backups"));
        work = Files.createDirectories(tmp.resolve("work"));
        reports = tmp.resolve("reports");
        history = new FileHistoryStore(reports.resolve("history.json"));
    }

    // ---- helpers
    // ------------------------------------------------------------------------------------

    private Path dump(PostgreSQLContainer c, String name, String... pgDumpArgs) throws Exception {
        List<String> cmd =
                new java.util.ArrayList<>(
                        List.of(
                                "pg_dump",
                                "-U",
                                c.getUsername(),
                                "-d",
                                "appdb",
                                "-f",
                                "/tmp/out.dump"));
        cmd.addAll(List.of(pgDumpArgs));
        var r = c.execInContainer(cmd.toArray(String[]::new));
        assertThat(r.getExitCode()).as(r.getStderr()).isZero();
        Path target = backups.resolve(name);
        c.copyFileFromContainer("/tmp/out.dump", target.toString());
        return target;
    }

    private Path dump16(String name) throws Exception {
        return dump(source16, name, "-Fc");
    }

    private Map<String, Object> baseConfig() {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("pg-restore-check.report-dir", reports.toString());
        p.put("pg-restore-check.docker.work-dir", work.toString());
        p.put("pg-restore-check.source.type", "local");
        p.put("pg-restore-check.source.path", backups.toString());
        p.put("pg-restore-check.source.pattern", "*.dump");
        p.put("pg-restore-check.source.max-age", "26h");
        p.put("pg-restore-check.targets[0].name", "production");
        p.put("pg-restore-check.targets[0].image", PG16);
        p.put("pg-restore-check.targets[0].extensions[0]", "pgcrypto");
        p.put("pg-restore-check.checks[0].table", "patients");
        p.put("pg-restore-check.checks[0].min-rows", "1000");
        p.put("pg-restore-check.checks[0].max-drop-percent", "20");
        p.put("pg-restore-check.checks[1].table", "visits");
        p.put("pg-restore-check.checks[1].min-rows", "1000");
        p.put("pg-restore-check.checks[1].freshness-column", "visited_at");
        p.put("pg-restore-check.checks[1].freshness-max-age", "1h");
        p.put(
                "pg-restore-check.checks[2].sql",
                "select count(*) from visits where visited_at > now() - interval '7 days'");
        p.put("pg-restore-check.checks[2].expect", "> 0");
        p.put("pg-restore-check.checks[3].foreign-keys", "true");
        p.put("pg-restore-check.checks[3].indexes[0]", "idx_visits_patient");
        p.put("pg-restore-check.checks[3].constraints[0]", "visits_patient_id_fkey");
        return p;
    }

    private RestoreCheckMetrics lastMetrics;

    private RunReport run(Map<String, Object> config) throws Exception {
        RestoreCheckProperties props = TestConfig.bind(config);
        var registry = new SimpleMeterRegistry();
        lastMetrics = new RestoreCheckMetrics(registry);
        var service =
                new RestoreCheckService(
                        props,
                        new BackupSourceFactory(props),
                        new DockerDatabaseRestorer(docker, props),
                        new CheckRunner(List.of(new BuiltInCheckProvider())),
                        history,
                        new ReportWriter(props.reportDir()),
                        lastMetrics,
                        new NotificationDispatcher(List.of(), false),
                        Clock.systemUTC());
        int volumesBefore = docker.listVolumesCmd().exec().getVolumes().size();

        RunReport report = service.run();

        assertNoLeftovers(volumesBefore);
        return report;
    }

    private void assertNoLeftovers(int volumesBefore) throws Exception {
        assertThat(
                        docker.listContainersCmd()
                                .withShowAll(true)
                                .withLabelFilter(Map.of(DockerDatabaseRestorer.LABEL, "true"))
                                .exec())
                .as("containers created by the tool")
                .isEmpty();
        assertThat(docker.listVolumesCmd().exec().getVolumes().size())
                .as("anonymous volumes")
                .isLessThanOrEqualTo(volumesBefore);
        try (Stream<Path> s = Files.list(work)) {
            assertThat(s.toList()).as("temporary files").isEmpty();
        }
    }

    private static long passed(RunReport.TargetReport t) {
        return t.checks().stream().filter(c -> c.status() == CheckStatus.PASSED).count();
    }

    // ---- tests
    // --------------------------------------------------------------------------------------

    @Test
    void healthyBackupRestoresIntoTwoVersionsAndPassesEveryCheck() throws Exception {
        Path dump = dump16("db-latest.dump");
        Map<String, Object> cfg = baseConfig();
        cfg.put("pg-restore-check.source.checksum", ChecksumVerifier.sha256(dump));
        cfg.put("pg-restore-check.targets[1].name", "upgrade-candidate");
        cfg.put("pg-restore-check.targets[1].image", PG17);

        RunReport report = run(cfg);

        assertThat(report.problems()).isEmpty();
        assertThat(report.status()).isEqualTo(RunStatus.OK);
        assertThat(report.source().checksumVerified()).isTrue();
        assertThat(report.source().dumpFormat()).isEqualTo("CUSTOM");
        assertThat(report.source().dumpServerVersion()).startsWith("16.");
        assertThat(report.source().ageSeconds()).isLessThan(300);
        assertThat(report.targets())
                .hasSize(2)
                .allSatisfy(t -> {
                    assertThat(t.ok()).as(t.name() + ": " + t.checks()).isTrue();
                    assertThat(t.restoreMs()).isPositive();
                    // connectivity + contents + 2 table-rows + freshness + sql + fk + idx
                    assertThat(passed(t)).isEqualTo(9);
                    // + constr
                    assertThat(t.warnings()).isEmpty();
                    assertThat(t.tables())
                            .extracting(c -> c.schema() + "." + c.name() + "=" + c.rows())
                            .containsExactly("public.patients=1500", "public.visits=3000");
                });
        assertThat(report.targets().get(0).serverVersion()).startsWith("16.");
        assertThat(report.targets().get(1).serverVersion()).startsWith("17.");
        assertThat(reports.resolve("latest.json")).exists();
        assertThat(history.previousRowCounts("production")).containsEntry("patients", 1500L);
        assertThat(Files.exists(dump)).as("the user's backup is never deleted").isTrue();
    }

    @Test
    void bindMountedBackupIsStillSupported() throws Exception {
        dump16("db-latest.dump");
        Map<String, Object> cfg = baseConfig();
        cfg.put("pg-restore-check.docker.backup-transfer", "mount");

        RunReport report = run(cfg);

        assertThat(report.status()).as(report.toString()).isEqualTo(RunStatus.OK);
    }

    @Test
    void plainSqlDumpIsSupported() throws Exception {
        dump(source16, "db.sql", "-Fp", "--no-owner", "--no-privileges");
        Map<String, Object> cfg = baseConfig();
        cfg.put("pg-restore-check.source.pattern", "*.sql");

        RunReport report = run(cfg);

        assertThat(report.status()).as(report.toString()).isEqualTo(RunStatus.OK);
        assertThat(report.source().dumpFormat()).isEqualTo("PLAIN");
    }

    private static Path gzip(Path file) throws Exception {
        Path compressed = file.resolveSibling(file.getFileName() + ".gz");
        try (var out = new GZIPOutputStream(Files.newOutputStream(compressed))) {
            Files.copy(file, out);
        }
        Files.delete(file);
        return compressed;
    }

    @Test
    void gzippedPlainSqlDumpIsSupported() throws Exception {
        Path dump = gzip(dump(source16, "db.sql", "-Fp", "--no-owner", "--no-privileges"));
        Map<String, Object> cfg = baseConfig();
        cfg.put("pg-restore-check.source.pattern", "*.sql.gz");
        cfg.put("pg-restore-check.source.checksum", ChecksumVerifier.sha256(dump));

        RunReport report = run(cfg);

        assertThat(report.status()).as(report.toString()).isEqualTo(RunStatus.OK);
        assertThat(report.source().dumpFormat()).isEqualTo("PLAIN (gzip)");
        assertThat(report.source().dumpServerVersion()).startsWith("16.");
        assertThat(report.source().checksumVerified()).isTrue();
    }

    @Test
    void gzippedCustomDumpIsSupported() throws Exception {
        gzip(dump16("db-latest.dump"));
        Map<String, Object> cfg = baseConfig();
        cfg.put("pg-restore-check.source.pattern", "*.dump.gz");

        RunReport report = run(cfg);

        assertThat(report.status()).as(report.toString()).isEqualTo(RunStatus.OK);
        assertThat(report.source().dumpFormat()).isEqualTo("CUSTOM (gzip)");
    }

    @Test
    void truncatedGzipDumpFailsWithoutRestoring() throws Exception {
        Path dump = gzip(dump16("db-latest.dump"));
        try (FileChannel ch = FileChannel.open(dump, StandardOpenOption.WRITE)) {
            ch.truncate(Files.size(dump) / 2);
        }
        Map<String, Object> cfg = baseConfig();
        cfg.put("pg-restore-check.source.pattern", "*.dump.gz");

        RunReport report = run(cfg);

        assertThat(report.status()).isEqualTo(RunStatus.FAILED);
        assertThat(report.problems()).anyMatch(p -> p.contains("could not be unpacked"));
        assertThat(report.targets()).isEmpty();
    }

    /** psql restores a cut off file without an error, so the tool has to notice it. */
    @Test
    void truncatedPlainSqlDumpFailsWithoutRestoring() throws Exception {
        Path dump = dump(source16, "db.sql", "-Fp", "--no-owner", "--no-privileges");
        try (FileChannel ch = FileChannel.open(dump, StandardOpenOption.WRITE)) {
            ch.truncate(Files.size(dump) / 2);
        }
        Map<String, Object> cfg = baseConfig();
        cfg.put("pg-restore-check.source.pattern", "*.sql");

        RunReport report = run(cfg);

        assertThat(report.status()).isEqualTo(RunStatus.FAILED);
        assertThat(report.problems()).anyMatch(p -> p.contains("Backup is incomplete"));
        assertThat(report.targets()).isEmpty();
    }

    @Test
    void tarDumpIsSupportedAndATruncatedOneFails() throws Exception {
        Path dump = dump(source16, "db.tar", "-Ft");
        Map<String, Object> cfg = baseConfig();
        cfg.put("pg-restore-check.source.pattern", "*.tar");
        assertThat(run(cfg).status()).isEqualTo(RunStatus.OK);

        try (FileChannel ch = FileChannel.open(dump, StandardOpenOption.WRITE)) {
            ch.truncate(Files.size(dump) * 9 / 10);
        }
        RunReport report = run(cfg);

        assertThat(report.status()).isEqualTo(RunStatus.FAILED);
        assertThat(report.problems()).anyMatch(p -> p.contains("Backup is incomplete"));
    }

    private Map<String, Object> configWithoutChecks() {
        Map<String, Object> cfg = baseConfig();
        cfg.keySet().removeIf(k -> k.startsWith("pg-restore-check.checks"));
        return cfg;
    }

    @Test
    void backupWithoutTablesFailsUnlessAllowed() throws Exception {
        dump(source16, "db-empty.dump", "-Fc", "--exclude-table=*");
        Map<String, Object> cfg = configWithoutChecks();

        RunReport report = run(cfg);

        assertThat(report.status()).isEqualTo(RunStatus.FAILED);
        assertThat(report.failedChecks()).isEqualTo(1);
        assertThat(report.targets().get(0).checks())
                .anySatisfy(c -> assertThat(c.message()).contains("contains no tables"));

        cfg.put("pg-restore-check.allow-empty", "true");
        assertThat(run(cfg).status()).isEqualTo(RunStatus.OK);
    }

    @Test
    void schemaOnlyBackupIsAcceptedWithAWarning() throws Exception {
        dump(source16, "db-schema.dump", "-Fc", "--schema-only");

        RunReport report = run(configWithoutChecks());

        assertThat(report.status()).as(report.toString()).isEqualTo(RunStatus.OK);
        assertThat(report.targets().get(0).warnings()).anyMatch(w -> w.contains("are empty"));
    }

    @Test
    void truncatedGzippedPlainSqlDumpFailsWithoutRestoring() throws Exception {
        Path dump = dump(source16, "db.sql", "-Fp", "--no-owner", "--no-privileges");
        try (FileChannel ch = FileChannel.open(dump, StandardOpenOption.WRITE)) {
            ch.truncate(Files.size(dump) / 2);
        }
        gzip(dump); // the archive itself is intact, as after "pg_dump | gzip"
        Map<String, Object> cfg = baseConfig();
        cfg.put("pg-restore-check.source.pattern", "*.sql.gz");

        RunReport report = run(cfg);

        assertThat(report.status()).isEqualTo(RunStatus.FAILED);
        assertThat(report.problems()).anyMatch(p -> p.contains("Backup is incomplete"));
        assertThat(report.targets()).isEmpty();
    }

    /** {@code pg_dump --create} restores into a database of its own, not into the checked one. */
    @Test
    void tablesInADatabaseCreatedByTheDumpAreFound() throws Exception {
        dump(source16, "db.sql", "-Fp", "--create", "--no-owner", "--no-privileges");
        assertTablesAreFoundInAppdb();
    }

    @Test
    void clusterDumpIsSupported() throws Exception {
        var r =
                source16.execInContainer(
                        "pg_dumpall", "-U", source16.getUsername(), "-f", "/tmp/all.sql");
        assertThat(r.getExitCode()).as(r.getStderr()).isZero();
        source16.copyFileFromContainer("/tmp/all.sql", backups.resolve("all.sql").toString());
        assertTablesAreFoundInAppdb();
    }

    private void assertTablesAreFoundInAppdb() throws Exception {
        Map<String, Object> cfg = configWithoutChecks();
        cfg.put("pg-restore-check.source.pattern", "*.sql");

        RunReport report = run(cfg);

        assertThat(report.status()).as(report.toString()).isEqualTo(RunStatus.OK);
        var target = report.targets().get(0);
        assertThat(target.warnings()).anyMatch(w -> w.contains("appdb"));
        assertThat(target.tables())
                .anySatisfy(t -> {
                    assertThat(t.schema()).isEqualTo("appdb.public");
                    assertThat(t.name()).isEqualTo("patients");
                    assertThat(t.rows()).isEqualTo(1500);
                });
    }

    @Test
    void tablesOfExtensionsAreNotContents() throws Exception {
        try (Connection conn =
                        DriverManager.getConnection(
                                source16.getJdbcUrl(),
                                source16.getUsername(),
                                source16.getPassword());
                Statement st = conn.createStatement()) {
            conn.setAutoCommit(false); // rolled back: other tests use the same database
            st.execute("create table extension_table (id int)");
            assertThat(TableInventory.collect(conn, Duration.ofMinutes(1)))
                    .anyMatch(t -> t.name().equals("extension_table"));
            st.execute("alter extension pgcrypto add table extension_table");
            assertThat(TableInventory.collect(conn, Duration.ofMinutes(1)))
                    .isNotEmpty()
                    .noneMatch(t -> t.name().equals("extension_table"));
            conn.rollback();
        }
    }

    /**
     * {@code pg_dump -n public} (e.g. choosing the schema in pgAdmin) writes {@code CREATE SCHEMA
     * public} into the archive. A fresh database already has that schema, so the restore has to
     * drop it first ({@code --clean --if-exists}) instead of failing with "schema already exists".
     */
    @Test
    void dumpThatCreatesThePublicSchemaIsRestored() throws Exception {
        dump(source16, "db-public.dump", "-Fc", "-n", "public");

        RunReport report = run(baseConfig());

        assertThat(report.status()).as(report.toString()).isEqualTo(RunStatus.OK);
        assertThat(report.targets().get(0).message()).doesNotContain("already exists");
    }

    @Test
    void tooOldBackupFailsButIsStillRestored() throws Exception {
        Path dump = dump16("db-old.dump");
        Files.setLastModifiedTime(dump, FileTime.from(Instant.now().minusSeconds(3 * 24 * 3600)));

        RunReport report = run(baseConfig());

        assertThat(report.status()).isEqualTo(RunStatus.FAILED);
        assertThat(report.problems()).anyMatch(p -> p.contains("too old"));
        assertThat(report.targets().get(0).ok()).isTrue();
        assertThat(history.lastSuccess()).isNull();
    }

    @Test
    void checksumMismatchFailsBeforeRestoring() throws Exception {
        dump16("db-latest.dump");
        Map<String, Object> cfg = baseConfig();
        cfg.put("pg-restore-check.source.checksum", "0".repeat(64));

        RunReport report = run(cfg);

        assertThat(report.status()).isEqualTo(RunStatus.FAILED);
        assertThat(report.problems()).anyMatch(p -> p.contains("Checksum mismatch"));
        assertThat(report.source().checksumVerified()).isFalse();
        assertThat(report.targets()).isEmpty();
    }

    @Test
    void corruptedDumpFails() throws Exception {
        Path dump = dump16("db-latest.dump");
        try (FileChannel ch = FileChannel.open(dump, StandardOpenOption.WRITE)) {
            ch.truncate(Files.size(dump) * 4 / 10);
        }

        RunReport report = run(baseConfig());

        assertThat(report.status()).isEqualTo(RunStatus.FAILED);
        assertThat(report.targets().get(0).ok()).isFalse();
        assertThat(report.targets().get(0).message()).contains("Restore failed");
    }

    @Test
    void dumpFromNewerPostgresThanTheTargetFailsWithAWarning() throws Exception {
        dump(source17, "db-from-17.dump", "-Fc");
        Map<String, Object> cfg = baseConfig();

        RunReport report = run(cfg); // target is Postgres 16

        assertThat(report.status()).isEqualTo(RunStatus.FAILED);
        assertThat(report.source().dumpServerVersion()).startsWith("17.");
        var target = report.targets().get(0);
        assertThat(target.ok()).isFalse();
        assertThat(target.warnings()).anyMatch(w -> w.contains("newer than the target 16"));
    }

    @Test
    void tooFewRowsAndFailingSqlAreReportedPerCheck() throws Exception {
        dump16("db-latest.dump");
        Map<String, Object> cfg = baseConfig();
        cfg.put("pg-restore-check.checks[0].min-rows", "100000");
        cfg.put("pg-restore-check.checks[2].expect", "= 0");

        RunReport report = run(cfg);

        assertThat(report.status()).isEqualTo(RunStatus.FAILED);
        var target = report.targets().get(0);
        assertThat(target.failedChecks()).isEqualTo(2);
        assertThat(target.checks())
                .anySatisfy(c -> {
                    assertThat(c.name()).isEqualTo("table-rows: patients");
                    assertThat(c.status()).isEqualTo(CheckStatus.FAILED);
                    assertThat(c.message()).contains("expected at least 100000");
                });
        assertThat(target.checks())
                .anySatisfy(c -> {
                    assertThat(c.name()).startsWith("sql: select count(*) from visits");
                    assertThat(c.status()).isEqualTo(CheckStatus.FAILED);
                });
        assertThat(target.checks())
                .filteredOn(c -> c.name().equals("foreign-keys"))
                .singleElement()
                .satisfies(c -> assertThat(c.status()).isEqualTo(CheckStatus.PASSED));
    }

    @Test
    void rowCountDropComparedToThePreviousRunIsDetected() throws Exception {
        dump16("db-latest.dump");
        history.recordSuccess(
                Instant.now().minusSeconds(86400), Map.of("production", Map.of("patients", 5000L)));

        RunReport report = run(baseConfig());

        assertThat(report.status()).isEqualTo(RunStatus.FAILED);
        assertThat(report.targets().get(0).checks())
                .anySatisfy(c -> {
                    assertThat(c.name()).isEqualTo("table-rows: patients");
                    assertThat(c.message()).contains("down 70.0%");
                });
    }

    @Test
    void missingExtensionAndMissingTableAreFailuresNotCrashes() throws Exception {
        dump16("db-latest.dump");
        Map<String, Object> cfg = baseConfig();
        cfg.put("pg-restore-check.targets[0].extensions[0]", "no_such_extension");
        RunReport report = run(cfg);
        assertThat(report.targets().get(0).message()).contains("no_such_extension");

        cfg = baseConfig();
        cfg.put("pg-restore-check.checks[4].table", "does_not_exist");
        report = run(cfg);
        assertThat(report.targets().get(0).checks())
                .anySatisfy(c -> assertThat(c.message()).contains("does not exist"));
    }

    @Test
    void targetContainerGetsTheConfiguredSharedMemory() throws Exception {
        Path dump = dump16("db-latest.dump");
        Map<String, Object> cfg = baseConfig();
        cfg.put("pg-restore-check.targets[0].shm-size", "128MB");
        RestoreCheckProperties props = TestConfig.bind(cfg);
        var restorer = new DockerDatabaseRestorer(docker, props);

        try (var backup = new BackupHandle(dump, null, null);
                var db =
                        restorer.restore(
                                props.targets().get(0),
                                backup,
                                DumpHeaderReader.read(dump),
                                "shm-test")) {
            var containers =
                    docker.listContainersCmd()
                            .withLabelFilter(Map.of(DockerDatabaseRestorer.LABEL_RUN, "shm-test"))
                            .exec();

            assertThat(containers).hasSize(1);
            var host = docker.inspectContainerCmd(containers.get(0).getId()).exec().getHostConfig();
            assertThat(host.getShmSize()).isEqualTo(128L * 1024 * 1024);
        }
    }

    @Test
    void theDatabaseContainerHasNoNetworkAndStillAsksForThePassword() throws Exception {
        Path dump = dump16("db-latest.dump");
        RestoreCheckProperties props = TestConfig.bind(baseConfig());
        var restorer = new DockerDatabaseRestorer(docker, props);

        try (var backup = new BackupHandle(dump, null, null);
                var db =
                        restorer.restore(
                                props.targets().get(0),
                                backup,
                                DumpHeaderReader.read(dump),
                                "no-network")) {
            var info = inspect("no-network");
            assertThat(info.getHostConfig().getNetworkMode()).isEqualTo("none");
            assertThat(info.getNetworkSettings().getNetworks().keySet()).containsOnly("none");
            // two connections at once, each with its own way through docker exec
            try (Connection first = db.connect();
                    Connection second = db.connect();
                    Statement st = second.createStatement()) {
                assertThat(first.isValid(5)).isTrue();
                // more than one buffer in each direction
                try (var echo = first.prepareStatement("select ?::text")) {
                    String big = "x".repeat(3_000_000);
                    echo.setString(1, big);
                    try (var rs = echo.executeQuery()) {
                        rs.next();
                        assertThat(rs.getString(1)).isEqualTo(big);
                    }
                }
                try (var rs =
                        st.executeQuery(
                                "select distinct auth_method from pg_hba_file_rules"
                                        + " where address in ('127.0.0.1', '::1')"
                                        + " and 'all' = any(database)")) {
                    rs.next();
                    assertThat(rs.getString(1)).isEqualTo("scram-sha-256");
                    assertThat(rs.next()).isFalse();
                }
                // nothing restored can be sent anywhere
                assertThatThrownBy(() ->
                                st.execute(
                                        "copy (select 1) to program"
                                                + " 'bash -c \"exec 3<>/dev/tcp/1.1.1.1/53\"'"))
                        .hasMessageContaining("program");
            }
        }
    }

    @Test
    void theNetworkCanBeSwitchedOn() throws Exception {
        Path dump = dump16("db-latest.dump");
        Map<String, Object> cfg = baseConfig();
        cfg.put("pg-restore-check.docker.network", "bridge");
        RestoreCheckProperties props = TestConfig.bind(cfg);
        var restorer = new DockerDatabaseRestorer(docker, props);

        try (var backup = new BackupHandle(dump, null, null);
                var db =
                        restorer.restore(
                                props.targets().get(0),
                                backup,
                                DumpHeaderReader.read(dump),
                                "bridged");
                Connection conn = db.connect()) {
            assertThat(conn.isValid(5)).isTrue();
            assertThat(inspect("bridged").getHostConfig().getNetworkMode()).isNotEqualTo("none");
        }
    }

    @Test
    void closingConnectionsDoesNotRestartTheServer() throws Exception {
        Path dump = dump16("db-latest.dump");
        RestoreCheckProperties props = TestConfig.bind(baseConfig());
        var restorer = new DockerDatabaseRestorer(docker, props);

        try (var backup = new BackupHandle(dump, null, null);
                var db =
                        restorer.restore(
                                props.targets().get(0),
                                backup,
                                DumpHeaderReader.read(dump),
                                "reconnect")) {
            for (int i = 0; i < 10; i++) {
                try (Connection conn = db.connect()) {
                    assertThat(conn.isValid(5)).isTrue();
                }
            }
            // the exec of the last connection ends a moment after the connection
            Thread.sleep(2_000);

            var log = new StringBuilder();
            docker.logContainerCmd(inspect("reconnect").getId())
                    .withStdOut(true)
                    .withStdErr(true)
                    .exec(
                            new ResultCallback.Adapter<Frame>() {
                                @Override
                                public void onNext(Frame frame) {
                                    log.append(new String(frame.getPayload()));
                                }
                            })
                    .awaitCompletion(10, TimeUnit.SECONDS);
            assertThat(log.toString())
                    .contains("database system is ready")
                    .doesNotContain("terminating any other active server processes");
        }
    }

    @Test
    void initdbArgumentsCannotSwitchThePasswordOff() throws Exception {
        Path dump = dump16("db-latest.dump");
        Map<String, Object> cfg = baseConfig();
        cfg.put("pg-restore-check.targets[0].initdb-args", "--auth=trust");
        RestoreCheckProperties props = TestConfig.bind(cfg);
        var restorer = new DockerDatabaseRestorer(docker, props);

        try (var backup = new BackupHandle(dump, null, null);
                var db =
                        restorer.restore(
                                props.targets().get(0),
                                backup,
                                DumpHeaderReader.read(dump),
                                "auth-trust");
                Connection conn = db.connect();
                Statement st = conn.createStatement();
                var rs =
                        st.executeQuery(
                                "select auth_method from pg_hba_file_rules"
                                        + " where address = '127.0.0.1' and 'all' = any(database)"
                                        + " order by line_number limit 1")) {
            rs.next();
            assertThat(rs.getString(1)).isEqualTo("scram-sha-256");
        }
    }

    @Test
    void anImageWithoutTheToolsOfTheTunnelIsRejectedBeforeTheRestore() throws Exception {
        Path dump = dump16("db-latest.dump");
        // built from the local test image, without dd
        String image =
                new ImageFromDockerfile("pgrc-test-without-dd", true)
                        .withDockerfileFromBuilder(b -> b.from(PG16).run("rm /bin/dd").build())
                        .get();
        Map<String, Object> cfg = baseConfig();
        cfg.put("pg-restore-check.targets[0].image", image);
        RestoreCheckProperties props = TestConfig.bind(cfg);
        var restorer = new DockerDatabaseRestorer(docker, props);

        try (var backup = new BackupHandle(dump, null, null)) {
            var info = DumpHeaderReader.read(dump);
            assertThatThrownBy(
                            () -> restorer.restore(props.targets().get(0), backup, info, "no-dd"))
                    .hasMessageContaining("lacks bash, dd or the postgres user")
                    .hasMessageContaining("docker.network: bridge");
        }
        assertThat(
                        docker.listContainersCmd()
                                .withShowAll(true)
                                .withLabelFilter(Map.of(DockerDatabaseRestorer.LABEL_RUN, "no-dd"))
                                .exec())
                .isEmpty();
    }

    private InspectContainerResponse inspect(String runId) {
        var containers =
                docker.listContainersCmd()
                        .withLabelFilter(Map.of(DockerDatabaseRestorer.LABEL_RUN, runId))
                        .exec();
        assertThat(containers).hasSize(1);
        return docker.inspectContainerCmd(containers.get(0).getId()).exec();
    }

    @Test
    void parallelJoinNeedsEnoughSharedMemory() throws Exception {
        Path dump = dump16("db-latest.dump");

        assertThatThrownBy(() -> parallelJoin(dump, "4MB", "shm-small"))
                .hasMessageContaining("could not resize shared memory segment");
        // no shm-size: the default of the tool
        assertThat(parallelJoin(dump, null, "shm-default")).isEqualTo(200_000);
    }

    /** Restores the dump and runs a parallel hash join that needs several MB of /dev/shm. */
    private long parallelJoin(Path dump, String shmSize, String runId) throws Exception {
        Map<String, Object> cfg = baseConfig();
        if (shmSize != null) {
            cfg.put("pg-restore-check.targets[0].shm-size", shmSize);
        }
        RestoreCheckProperties props = TestConfig.bind(cfg);
        var restorer = new DockerDatabaseRestorer(docker, props);

        try (var backup = new BackupHandle(dump, null, null);
                var db =
                        restorer.restore(
                                props.targets().get(0),
                                backup,
                                DumpHeaderReader.read(dump),
                                runId);
                Connection conn = db.connect();
                Statement st = conn.createStatement()) {
            st.execute(
                    "create table big as select g as id, repeat('x', 100) as filler "
                            + "from generate_series(1, 200000) g");
            st.execute("analyze big");
            st.execute("set parallel_setup_cost = 0");
            st.execute("set parallel_tuple_cost = 0");
            st.execute("set min_parallel_table_scan_size = 0");
            st.execute("set max_parallel_workers_per_gather = 2");
            st.execute("set work_mem = '256MB'");
            st.execute("set enable_mergejoin = off");
            st.execute("set enable_nestloop = off");
            try (var rs =
                    st.executeQuery("select count(*) from big a join big b using (id, filler)")) {
                rs.next();
                return rs.getLong(1);
            }
        }
    }

    @Test
    void staleContainersFromInterruptedRunsAreRemoved() throws Exception {
        dump16("db-latest.dump");
        String leftover =
                docker.createContainerCmd(PG16)
                        .withName("pgrc-leftover-test")
                        .withLabels(Map.of(DockerDatabaseRestorer.LABEL, "true"))
                        .withEnv("POSTGRES_PASSWORD=x")
                        .exec()
                        .getId();
        assertThat(docker.inspectContainerCmd(leftover).exec()).isNotNull();
        Map<String, Object> cfg = baseConfig();
        cfg.put("pg-restore-check.docker.stale-container-age", "0s");

        RunReport report = run(cfg); // also asserts that no labelled container remains

        assertThat(report.status()).isEqualTo(RunStatus.OK);
    }
}
