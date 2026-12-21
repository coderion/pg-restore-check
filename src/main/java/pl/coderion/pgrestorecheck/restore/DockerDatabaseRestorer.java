package pl.coderion.pgrestorecheck.restore;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.api.async.ResultCallback;
import com.github.dockerjava.api.command.CreateContainerCmd;
import com.github.dockerjava.api.command.InspectContainerResponse;
import com.github.dockerjava.api.command.InspectExecResponse;
import com.github.dockerjava.api.exception.NotFoundException;
import com.github.dockerjava.api.model.AccessMode;
import com.github.dockerjava.api.model.Bind;
import com.github.dockerjava.api.model.Container;
import com.github.dockerjava.api.model.ExposedPort;
import com.github.dockerjava.api.model.Frame;
import com.github.dockerjava.api.model.HostConfig;
import com.github.dockerjava.api.model.PortBinding;
import com.github.dockerjava.api.model.Ports;
import com.github.dockerjava.api.model.PullResponseItem;
import com.github.dockerjava.api.model.StreamType;
import com.github.dockerjava.api.model.Volume;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import pl.coderion.pgrestorecheck.config.RestoreCheckProperties;
import pl.coderion.pgrestorecheck.config.RestoreCheckProperties.Target;
import pl.coderion.pgrestorecheck.restore.DumpInfo.Format;
import pl.coderion.pgrestorecheck.source.BackupHandle;

/**
 * Restores a backup inside a throwaway Postgres container.
 *
 * <p>Design notes:
 *
 * <ul>
 *   <li>{@code pg_restore}/{@code psql} run <em>inside</em> the container, so client and server
 *       versions match.
 *   <li>The backup file is bind-mounted read-only; it is never copied into memory.
 *   <li>The database password is random and never logged; the port is only published on 127.0.0.1
 *       (or the container IP is used when this tool itself runs in Docker).
 *   <li>Containers carry labels so that leftovers of crashed runs can be found and removed.
 * </ul>
 */
public class DockerDatabaseRestorer implements DatabaseRestorer {

    public static final String LABEL = "pl.coderion.pg-restore-check";
    public static final String LABEL_RUN = LABEL + ".run-id";
    public static final String LABEL_TARGET = LABEL + ".target";

    static final String DB = "restored";
    static final String USER = "postgres";
    private static final String BACKUP_PATH = "/backup/dump";

    /**
     * Restores a custom/tar archive without its {@code CREATE SCHEMA public} entry. {@code pg_dump
     * -n public} (e.g. the schema picked in pgAdmin) writes that entry, but a fresh database
     * already has the schema, so the restore would stop with "schema public already exists". Only
     * that one TOC entry is skipped; the schema's comment, privileges and objects are restored. A
     * failing {@code pg_restore -l} (corrupt archive) aborts the script instead of restoring an
     * empty list.
     */
    private static final String PG_RESTORE_SCRIPT =
            """
            set -eo pipefail
            dump=$1; shift
            pg_restore -l "$dump" \
              | { grep -v -E '^[0-9]+; [0-9]+ [0-9]+ SCHEMA - public ' || [ $? -eq 1 ]; } \
              > /tmp/restore.toc
            exec pg_restore "$@" -L /tmp/restore.toc "$dump"
            """;

    private static final Logger log = LoggerFactory.getLogger(DockerDatabaseRestorer.class);
    private static final SecureRandom RANDOM = new SecureRandom();

    private final DockerClient docker;
    private final RestoreCheckProperties.Docker cfg;
    private final Set<String> activeContainers = ConcurrentHashMap.newKeySet();

    public DockerDatabaseRestorer(DockerClient docker, RestoreCheckProperties props) {
        this.docker = docker;
        this.cfg = props.docker();
    }

    @Override
    public void preflight() {
        try {
            docker.pingCmd().exec();
        } catch (Exception e) {
            throw new EnvironmentException(
                    "Docker is not reachable: "
                            + e.getMessage()
                            + " (check DOCKER_HOST or the Docker socket mount)",
                    e);
        }
    }

    @Override
    public int cleanupStale() {
        int removed = 0;
        try {
            List<Container> stale =
                    docker.listContainersCmd()
                            .withShowAll(true)
                            .withLabelFilter(Map.of(LABEL, "true"))
                            .exec();
            Instant cutoff = Instant.now().minus(cfg.staleContainerAge());
            for (Container c : stale) {
                if (activeContainers.contains(c.getId())) {
                    continue;
                }
                if (Instant.ofEpochSecond(c.getCreated()).isBefore(cutoff)) {
                    log.warn(
                            "Removing stale container {} left by an interrupted run",
                            c.getId().substring(0, 12));
                    removeContainer(c.getId());
                    removed++;
                }
            }
        } catch (RuntimeException e) {
            log.warn("Could not clean up stale containers: {}", e.getMessage());
        }
        return removed;
    }

    @PreDestroy
    void destroy() {
        for (String id : Set.copyOf(activeContainers)) {
            removeContainer(id);
        }
    }

    @Override
    public RestoredDatabase restore(
            Target target, BackupHandle backup, DumpInfo dump, String runId) {
        List<String> warnings = new ArrayList<>();
        String password = randomPassword();
        long startedAt = System.nanoTime();
        String containerId = null;
        String serverVersion = null;
        try {
            pullIfMissing(target.image());
            if (dump.format() == Format.GZIP) {
                throw new RestoreException(
                        "Compressed (gzip) dumps are not supported yet; "
                                + "use pg_dump -Fc (custom format) or an uncompressed plain SQL dump");
            }
            boolean publish = !useContainerIp();
            containerId = createContainer(target, backup.file(), password, runId, publish);
            activeContainers.add(containerId);
            docker.startContainerCmd(containerId).exec();

            waitUntilReady(containerId, password, target.startupTimeout());
            serverVersion = queryScalar(containerId, password, "show server_version");
            Integer targetMajor = parseMajor(serverVersion);
            if (dump.sourceMajor() != null
                    && targetMajor != null
                    && dump.sourceMajor() > targetMajor) {
                warnings.add(
                        "Dump was created by PostgreSQL "
                                + dump.sourceMajor()
                                + " which is newer than the target "
                                + targetMajor
                                + "; a logical dump cannot be restored on an older server");
            }
            for (String ext : target.extensions()) {
                ExecResult r =
                        exec(
                                containerId,
                                password,
                                Duration.ofMinutes(2),
                                psql("-c", "CREATE EXTENSION IF NOT EXISTS \"" + ext + "\""));
                if (r.exitCode() != 0) {
                    throw new RestoreException(
                            "Could not enable extension '" + ext + "': " + r.errorSummary(),
                            0,
                            serverVersion,
                            warnings,
                            null);
                }
            }
            long startupMillis = Duration.ofNanos(System.nanoTime() - startedAt).toMillis();

            long restoreStart = System.nanoTime();
            ExecResult result =
                    exec(
                            containerId,
                            password,
                            target.restoreTimeout(),
                            restoreCommand(target, dump));
            long restoreMillis = Duration.ofNanos(System.nanoTime() - restoreStart).toMillis();
            if (result.exitCode() != 0) {
                throw new RestoreException(
                        "Restore failed (exit code "
                                + result.exitCode()
                                + "): "
                                + result.errorSummary(),
                        restoreMillis,
                        serverVersion,
                        warnings,
                        null);
            }
            String url = jdbcUrl(containerId, publish);
            String id = containerId;
            return new RestoredDatabase(
                    url,
                    USER,
                    password,
                    () -> {
                        activeContainers.remove(id);
                        removeContainer(id);
                    },
                    startupMillis,
                    restoreMillis,
                    serverVersion,
                    warnings);
        } catch (RestoreException e) {
            cleanupAfterFailure(containerId);
            throw e;
        } catch (Exception e) {
            cleanupAfterFailure(containerId);
            throw new RestoreException(describe(e), 0, serverVersion, warnings, e);
        }
    }

    // ---- container lifecycle ------------------------------------------------------------------

    private String createContainer(
            Target target, Path backupFile, String password, String runId, boolean publish) {
        List<String> cmd =
                new ArrayList<>(
                        List.of(
                                "postgres",
                                "-c",
                                "fsync=off",
                                "-c",
                                "synchronous_commit=off",
                                "-c",
                                "full_page_writes=off"));
        cmd.addAll(target.serverArgs());

        List<String> env =
                new ArrayList<>(List.of("POSTGRES_PASSWORD=" + password, "POSTGRES_DB=" + DB));
        if (target.initdbArgs() != null && !target.initdbArgs().isBlank()) {
            env.add("POSTGRES_INITDB_ARGS=" + target.initdbArgs());
        }

        HostConfig host =
                HostConfig.newHostConfig()
                        .withBinds(
                                new Bind(
                                        backupFile.toAbsolutePath().toString(),
                                        new Volume(BACKUP_PATH),
                                        AccessMode.ro));
        ExposedPort pg = ExposedPort.tcp(5432);
        if (publish) {
            host.withPortBindings(new PortBinding(Ports.Binding.bindIp("127.0.0.1"), pg));
        }

        CreateContainerCmd create =
                docker.createContainerCmd(target.image())
                        .withName("pgrc-" + runId + "-" + sanitize(target.name()))
                        .withLabels(
                                Map.of(
                                        LABEL,
                                        "true",
                                        LABEL_RUN,
                                        runId,
                                        LABEL_TARGET,
                                        target.name()))
                        .withEnv(env)
                        .withCmd(cmd)
                        .withExposedPorts(pg)
                        .withHostConfig(host);
        return create.exec().getId();
    }

    private void cleanupAfterFailure(String containerId) {
        if (containerId != null) {
            activeContainers.remove(containerId);
            removeContainer(containerId);
        }
    }

    void removeContainer(String id) {
        try {
            docker.removeContainerCmd(id).withForce(true).withRemoveVolumes(true).exec();
        } catch (NotFoundException e) {
            // already gone
        } catch (RuntimeException e) {
            log.warn(
                    "Could not remove container {}: {}",
                    id.substring(0, Math.min(12, id.length())),
                    e.getMessage());
        }
    }

    private void pullIfMissing(String image) throws InterruptedException {
        try {
            docker.inspectImageCmd(image).exec();
            return;
        } catch (NotFoundException e) {
            log.info("Pulling image {}", image);
        }
        boolean done =
                docker.pullImageCmd(image)
                        .exec(new ResultCallback.Adapter<PullResponseItem>())
                        .awaitCompletion(cfg.pullTimeout().toMillis(), TimeUnit.MILLISECONDS);
        if (!done) {
            throw new RestoreException("Pulling image " + image + " timed out");
        }
        try {
            docker.inspectImageCmd(image).exec();
        } catch (NotFoundException e) {
            throw new RestoreException(
                    "Image " + image + " could not be pulled (does the tag exist?)");
        }
    }

    // ---- readiness and connection
    // ----------------------------------------------------------------

    private void waitUntilReady(String containerId, String password, Duration timeout)
            throws InterruptedException {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            InspectContainerResponse info = docker.inspectContainerCmd(containerId).exec();
            if (!Boolean.TRUE.equals(info.getState().getRunning())) {
                throw new RestoreException(
                        "Container exited during startup: " + logTail(containerId));
            }
            ExecResult r =
                    exec(
                            containerId,
                            password,
                            Duration.ofSeconds(15),
                            "pg_isready",
                            "-h",
                            "127.0.0.1",
                            "-U",
                            USER,
                            "-d",
                            DB);
            if (r.exitCode() == 0) {
                ExecResult q =
                        exec(
                                containerId,
                                password,
                                Duration.ofSeconds(15),
                                psql("-tAc", "select 1"));
                if (q.exitCode() == 0) {
                    return;
                }
            }
            Thread.sleep(500);
        }
        throw new RestoreException(
                "Postgres did not become ready within " + timeout + ": " + logTail(containerId));
    }

    private String queryScalar(String containerId, String password, String sql) {
        ExecResult r = exec(containerId, password, Duration.ofSeconds(30), psql("-tAc", sql));
        if (r.exitCode() != 0) {
            throw new RestoreException("Query failed: " + r.errorSummary());
        }
        return r.stdout().trim();
    }

    private boolean useContainerIp() {
        return switch (cfg.connectMode()) {
            case CONTAINER_IP -> true;
            case PUBLISHED_PORT -> false;
            case AUTO -> Files.exists(Path.of("/.dockerenv"));
        };
    }

    private String jdbcUrl(String containerId, boolean published) {
        InspectContainerResponse info = docker.inspectContainerCmd(containerId).exec();
        if (published) {
            Ports.Binding[] bindings =
                    info.getNetworkSettings().getPorts().getBindings().get(ExposedPort.tcp(5432));
            if (bindings == null || bindings.length == 0) {
                throw new RestoreException("Docker did not publish the Postgres port");
            }
            return "jdbc:postgresql://127.0.0.1:" + bindings[0].getHostPortSpec() + "/" + DB;
        }
        String ip = info.getNetworkSettings().getIpAddress();
        if (ip == null || ip.isBlank()) {
            ip =
                    info.getNetworkSettings().getNetworks().values().stream()
                            .map(n -> n.getIpAddress())
                            .filter(a -> a != null && !a.isBlank())
                            .findFirst()
                            .orElse(null);
        }
        if (ip == null) {
            throw new RestoreException("Could not determine the container IP address");
        }
        return "jdbc:postgresql://" + ip + ":5432/" + DB;
    }

    // ---- commands
    // ---------------------------------------------------------------------------------

    private static String[] psql(String... args) {
        List<String> cmd =
                new ArrayList<>(
                        List.of(
                                "psql",
                                "-h",
                                "127.0.0.1",
                                "-U",
                                USER,
                                "-d",
                                DB,
                                "-v",
                                "ON_ERROR_STOP=1"));
        cmd.addAll(List.of(args));
        return cmd.toArray(String[]::new);
    }

    private static String[] restoreCommand(Target target, DumpInfo dump) {
        List<String> cmd = new ArrayList<>();
        if (dump.format() == Format.PLAIN) {
            cmd.addAll(
                    List.of(
                            "psql",
                            "-h",
                            "127.0.0.1",
                            "-U",
                            USER,
                            "-d",
                            DB,
                            "-v",
                            "ON_ERROR_STOP=1",
                            "-q"));
            cmd.addAll(target.restoreArgs());
            cmd.addAll(List.of("-f", BACKUP_PATH));
        } else {
            // pg_restore runs through a small bash wrapper (see PG_RESTORE_SCRIPT); the archive
            // path is $1 and everything after it is passed to pg_restore unchanged.
            cmd.addAll(List.of("bash", "-c", PG_RESTORE_SCRIPT, "pg-restore", BACKUP_PATH));
            cmd.addAll(
                    List.of(
                            "-h",
                            "127.0.0.1",
                            "-U",
                            USER,
                            "-d",
                            DB,
                            "--no-owner",
                            "--no-privileges",
                            "--exit-on-error"));
            if (target.jobs() > 1) {
                cmd.addAll(List.of("--jobs", String.valueOf(target.jobs())));
            }
            cmd.addAll(target.restoreArgs());
        }
        return cmd.toArray(String[]::new);
    }

    private record ExecResult(long exitCode, String stdout, String stderr) {
        String errorSummary() {
            String text = (stderr.isBlank() ? stdout : stderr).trim();
            return text.isEmpty() ? "no output" : text;
        }
    }

    private ExecResult exec(String containerId, String password, Duration timeout, String... cmd) {
        try {
            String execId =
                    docker.execCreateCmd(containerId)
                            .withUser("root")
                            .withAttachStdout(true)
                            .withAttachStderr(true)
                            .withEnv(List.of("PGPASSWORD=" + password))
                            .withCmd(cmd)
                            .exec()
                            .getId();
            Tail out = new Tail(8_000);
            Tail err = new Tail(8_000);
            var callback =
                    new ResultCallback.Adapter<Frame>() {
                        @Override
                        public void onNext(Frame frame) {
                            (frame.getStreamType() == StreamType.STDERR ? err : out)
                                    .append(frame.getPayload());
                        }
                    };
            docker.execStartCmd(execId).exec(callback);
            if (!callback.awaitCompletion(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
                callback.close();
                throw new RestoreException("Command timed out after " + timeout + ": " + cmd[0]);
            }
            InspectExecResponse inspect = docker.inspectExecCmd(execId).exec();
            for (int i = 0; i < 50 && Boolean.TRUE.equals(inspect.isRunning()); i++) {
                Thread.sleep(100);
                inspect = docker.inspectExecCmd(execId).exec();
            }
            Long code = inspect.getExitCodeLong();
            return new ExecResult(code == null ? -1 : code, out.toString(), err.toString());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RestoreException("Interrupted");
        } catch (IOException e) {
            throw new RestoreException("Docker exec failed: " + e.getMessage());
        }
    }

    private String logTail(String containerId) {
        try {
            Tail tail = new Tail(2_000);
            docker.logContainerCmd(containerId)
                    .withStdOut(true)
                    .withStdErr(true)
                    .withTail(20)
                    .exec(
                            new ResultCallback.Adapter<Frame>() {
                                @Override
                                public void onNext(Frame f) {
                                    tail.append(f.getPayload());
                                }
                            })
                    .awaitCompletion(10, TimeUnit.SECONDS);
            return tail.toString().trim();
        } catch (Exception e) {
            return "(logs unavailable)";
        }
    }

    // ---- helpers
    // ------------------------------------------------------------------------------------

    private static Integer parseMajor(String version) {
        return DumpHeaderReader.majorOf(version);
    }

    private static String randomPassword() {
        byte[] bytes = new byte[18];
        RANDOM.nextBytes(bytes);
        return HexFormat.of().formatHex(bytes);
    }

    private static String sanitize(String name) {
        return name.replaceAll("[^A-Za-z0-9_.-]", "-");
    }

    private static String describe(Exception e) {
        return e.getClass().getSimpleName() + (e.getMessage() == null ? "" : ": " + e.getMessage());
    }

    /** Keeps only the last N characters of a stream. */
    private static final class Tail {
        private final int max;
        private final StringBuilder sb = new StringBuilder();

        Tail(int max) {
            this.max = max;
        }

        synchronized void append(byte[] bytes) {
            sb.append(new String(bytes, StandardCharsets.UTF_8));
            if (sb.length() > max) {
                sb.delete(0, sb.length() - max);
            }
        }

        @Override
        public synchronized String toString() {
            return sb.toString();
        }
    }
}
