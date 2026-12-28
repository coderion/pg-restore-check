package pl.coderion.pgrestorecheck.app;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import java.util.zip.GZIPOutputStream;

import com.github.dockerjava.api.DockerClient;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.postgresql.PostgreSQLContainer;

import pl.coderion.pgrestorecheck.TestConfig;
import pl.coderion.pgrestorecheck.check.BuiltInCheckProvider;
import pl.coderion.pgrestorecheck.check.CheckRunner;
import pl.coderion.pgrestorecheck.check.FileHistoryStore;
import pl.coderion.pgrestorecheck.config.RestoreCheckProperties;
import pl.coderion.pgrestorecheck.metrics.RestoreCheckMetrics;
import pl.coderion.pgrestorecheck.notify.NotificationDispatcher;
import pl.coderion.pgrestorecheck.report.ReportWriter;
import pl.coderion.pgrestorecheck.report.RunReport;
import pl.coderion.pgrestorecheck.report.RunStatus;
import pl.coderion.pgrestorecheck.restore.DockerClientFactory;
import pl.coderion.pgrestorecheck.restore.DockerDatabaseRestorer;
import pl.coderion.pgrestorecheck.source.BackupSourceFactory;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Point-in-time recovery against a real cluster: a base backup is taken with {@code pg_basebackup},
 * more rows are written and their WAL is archived, then the tool recovers the backup.
 */
class PitrFlowIT {

    static final String PG16 = "postgres:16-alpine";

    @TempDir static Path shared;
    static Path backups;
    static Path wal;
    static Instant betweenRows;
    static DockerClient docker;

    @TempDir Path tmp;
    Path work;

    @BeforeAll
    static void takeBackupAndArchiveWal() throws Exception {
        backups = Files.createDirectories(shared.resolve("backups"));
        wal = Files.createDirectories(shared.resolve("wal"));
        try (PostgreSQLContainer source = new PostgreSQLContainer(PG16).withDatabaseName("appdb")) {
            source.withCommand(
                    "postgres",
                    "-c",
                    "wal_level=replica",
                    "-c",
                    "archive_mode=on",
                    "-c",
                    "archive_command=mkdir -p /tmp/wal && cp %p /tmp/wal/%f");
            source.start();
            try (Connection conn =
                            DriverManager.getConnection(
                                    source.getJdbcUrl(),
                                    source.getUsername(),
                                    source.getPassword());
                    Statement st = conn.createStatement()) {
                st.execute("create table events (id int primary key)");
                st.execute("insert into events values (1)");
                var backup =
                        source.execInContainer(
                                "sh",
                                "-c",
                                "PGPASSWORD="
                                        + source.getPassword()
                                        + " pg_basebackup -h 127.0.0.1 -U "
                                        + source.getUsername()
                                        + " -Ft -z -X fetch -c fast -D - > /tmp/base.tar.gz");
                assertThat(backup.getExitCode()).as(backup.getStderr()).isZero();
                st.execute("insert into events values (2)");
                Thread.sleep(1500);
                try (ResultSet rs = st.executeQuery("select clock_timestamp()")) {
                    rs.next();
                    betweenRows = rs.getTimestamp(1).toInstant();
                }
                Thread.sleep(1500);
                st.execute("insert into events values (3)");
                String last;
                try (ResultSet rs =
                        st.executeQuery("select pg_walfile_name(pg_current_wal_lsn())")) {
                    rs.next();
                    last = rs.getString(1);
                }
                st.execute("select pg_switch_wal()");
                var archived =
                        source.execInContainer(
                                "sh",
                                "-c",
                                "for i in $(seq 60); do [ -f /tmp/wal/"
                                        + last
                                        + " ] && exit 0; sleep 0.5; done; exit 1");
                assertThat(archived.getExitCode()).as("last segment archived").isZero();
                source.copyFileFromContainer(
                        "/tmp/base.tar.gz", backups.resolve("base.tar.gz").toString());
                var list = source.execInContainer("ls", "/tmp/wal");
                for (String name : list.getStdout().trim().split("\\s+")) {
                    source.copyFileFromContainer("/tmp/wal/" + name, wal.resolve(name).toString());
                }
                // one segment is kept compressed, as many archive scripts do
                Path segment = wal.resolve(last);
                try (var out =
                        new GZIPOutputStream(Files.newOutputStream(wal.resolve(last + ".gz")))) {
                    Files.copy(segment, out);
                }
                Files.delete(segment);
            }
        }
        docker =
                DockerClientFactory.create(
                        TestConfig.bind(Map.of("pg-restore-check.mode", "run-once")));
    }

    @AfterAll
    static void closeDocker() throws Exception {
        docker.close();
    }

    @BeforeEach
    void dirs() throws Exception {
        work = Files.createDirectories(tmp.resolve("work"));
    }

    private Map<String, Object> config(int expectedRows) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("pg-restore-check.report-dir", tmp.resolve("reports").toString());
        p.put("pg-restore-check.docker.work-dir", work.toString());
        p.put("pg-restore-check.source.type", "local");
        p.put("pg-restore-check.source.path", backups.toString());
        p.put("pg-restore-check.source.pattern", "base*.tar.gz");
        p.put("pg-restore-check.source.physical.wal-path", wal.toString());
        p.put("pg-restore-check.source.physical.database", "appdb");
        p.put("pg-restore-check.source.physical.user", "test");
        p.put("pg-restore-check.targets[0].name", "production");
        p.put("pg-restore-check.targets[0].image", PG16);
        p.put("pg-restore-check.checks[0].sql", "select count(*) from events");
        p.put("pg-restore-check.checks[0].expect", "= " + expectedRows);
        return p;
    }

    private RunReport run(Map<String, Object> config) throws Exception {
        RestoreCheckProperties props = TestConfig.bind(config);
        var service =
                new RestoreCheckService(
                        props,
                        new BackupSourceFactory(props),
                        new DockerDatabaseRestorer(docker, props),
                        new CheckRunner(List.of(new BuiltInCheckProvider())),
                        new FileHistoryStore(tmp.resolve("reports").resolve("history.json")),
                        new ReportWriter(props.reportDir()),
                        new RestoreCheckMetrics(new SimpleMeterRegistry()),
                        new NotificationDispatcher(List.of(), false),
                        Clock.systemUTC());
        RunReport report = service.run();
        assertThat(
                        docker.listContainersCmd()
                                .withShowAll(true)
                                .withLabelFilter(Map.of(DockerDatabaseRestorer.LABEL, "true"))
                                .exec())
                .as("containers created by the tool")
                .isEmpty();
        try (Stream<Path> s = Files.list(work)) {
            assertThat(s.toList()).as("temporary files").isEmpty();
        }
        return report;
    }

    @Test
    void replaysAllArchivedWalWhenNoTargetTimeIsSet() throws Exception {
        RunReport report = run(config(3));

        assertThat(report.status()).as(report.toString()).isEqualTo(RunStatus.OK);
        assertThat(report.source().dumpFormat()).isEqualTo("PHYSICAL");
        assertThat(report.targets().get(0).serverVersion()).startsWith("16.");
    }

    @Test
    void bindMountedBackupAndWalAreStillSupported() throws Exception {
        Map<String, Object> cfg = config(3);
        cfg.put("pg-restore-check.docker.backup-transfer", "mount");

        RunReport report = run(cfg);

        assertThat(report.status()).as(report.toString()).isEqualTo(RunStatus.OK);
    }

    @Test
    void recoversToTheTargetTime() throws Exception {
        Map<String, Object> cfg = config(2);
        cfg.put("pg-restore-check.source.physical.target-time", betweenRows.toString());

        RunReport report = run(cfg);

        assertThat(report.status()).as(report.toString()).isEqualTo(RunStatus.OK);
    }

    @Test
    void targetTimeThatTheArchiveDoesNotReachFails() throws Exception {
        Map<String, Object> cfg = config(3);
        cfg.put(
                "pg-restore-check.source.physical.target-time",
                Instant.now().plusSeconds(3600).toString());

        RunReport report = run(cfg);

        assertThat(report.status()).isEqualTo(RunStatus.FAILED);
        assertThat(report.targets().get(0).message()).contains("recovery target");
    }

    @Test
    void imageWithAnotherMajorVersionIsRejectedWithAClearMessage() throws Exception {
        Map<String, Object> cfg = config(3);
        cfg.put("pg-restore-check.targets[0].image", "postgres:17-alpine");

        RunReport report = run(cfg);

        assertThat(report.status()).isEqualTo(RunStatus.FAILED);
        assertThat(report.targets().get(0).message()).contains("same major version");
    }
}
