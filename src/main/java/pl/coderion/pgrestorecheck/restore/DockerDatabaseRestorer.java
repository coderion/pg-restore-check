package pl.coderion.pgrestorecheck.restore;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.api.async.ResultCallback;
import com.github.dockerjava.api.command.CreateContainerCmd;
import com.github.dockerjava.api.command.InspectContainerResponse;
import com.github.dockerjava.api.command.InspectExecResponse;
import com.github.dockerjava.api.exception.ConflictException;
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
import pl.coderion.pgrestorecheck.config.RestoreCheckProperties.BackupTransfer;
import pl.coderion.pgrestorecheck.config.RestoreCheckProperties.Network;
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
 *   <li>The backup file is streamed into the container, or bind-mounted read-only ({@code
 *       docker.backup-transfer}); it is never loaded into memory.
 *   <li>The container has no network: JDBC goes through {@code docker exec} ({@link ExecTunnel}).
 *       The database password is random and never logged.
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

    private static final String WAL_PATH = "/wal";

    // the server rejects the "Z" suffix in recovery_target_time, so the offset is spelled out
    private static final DateTimeFormatter TARGET_TIME =
            DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss.SSSSSS'+00'").withZone(ZoneOffset.UTC);

    /**
     * Entrypoint of the container for a physical backup: unpacks the base backup into an empty data
     * directory and starts Postgres in recovery mode. The arguments are passed to {@code postgres}.
     * The host authentication of the source cluster is replaced, because its passwords are not
     * known here.
     */
    private static final String PHYSICAL_SCRIPT =
            """
            set -euo pipefail
            mkdir -p "$PGDATA"
            gz=
            [ "$(head -c 2 /backup/dump | od -An -tx1 | tr -d ' ')" = 1f8b ] && gz=z
            tar -x${gz}f /backup/dump -C "$PGDATA"
            [ -f "$PGDATA/PG_VERSION" ] || { echo "not a base backup: no PG_VERSION in the archive"; exit 1; }
            backup_major=$(cat "$PGDATA/PG_VERSION")
            image_major=$(postgres --version | sed -E 's/^[^0-9]*([0-9]+).*/\\1/')
            [ "$backup_major" = "$image_major" ] || {
              echo "the base backup is from PostgreSQL $backup_major but the target image runs $image_major;" \
                "a physical backup needs the same major version"
              exit 1
            }
            # Debian packages keep the configuration outside the data directory
            touch "$PGDATA/postgresql.conf" "$PGDATA/pg_ident.conf" "$PGDATA/recovery.signal"
            rm -f "$PGDATA/standby.signal"
            printf 'local all all trust\nhost all all all scram-sha-256\n' > /tmp/pg_hba.conf
            chmod 644 /tmp/pg_hba.conf
            chown -R postgres:postgres "$PGDATA"
            chmod 700 "$PGDATA"
            exec gosu postgres postgres -D "$PGDATA" "$@"
            """;

    /**
     * Server settings that override the source cluster's configuration, mostly so that the restored
     * copy cannot reach production: no archiving, no replication, no subscriptions and no preloaded
     * background workers.
     */
    private static final List<String> PHYSICAL_SETTINGS =
            List.of(
                    "hba_file=/tmp/pg_hba.conf",
                    "listen_addresses=*",
                    "port=5432",
                    "unix_socket_directories=/var/run/postgresql",
                    "ssl=off",
                    "logging_collector=off",
                    "log_statement=none",
                    "default_transaction_read_only=off",
                    "password_encryption=scram-sha-256",
                    "archive_mode=off",
                    "primary_conninfo=",
                    "primary_slot_name=",
                    "synchronous_standby_names=",
                    "max_logical_replication_workers=0",
                    "shared_preload_libraries=",
                    "restore_command=if [ -f /wal/%f ]; then cp /wal/%f %p;"
                            + " else [ -f /wal/%f.gz ] && gunzip -c /wal/%f.gz > %p; fi",
                    "recovery_target_action=promote");

    private static final Logger log = LoggerFactory.getLogger(DockerDatabaseRestorer.class);
    private static final SecureRandom RANDOM = new SecureRandom();

    private final DockerClient docker;
    private final RestoreCheckProperties.Docker cfg;
    private final RestoreCheckProperties.Physical physical;
    private final Set<String> activeContainers = ConcurrentHashMap.newKeySet();

    public DockerDatabaseRestorer(DockerClient docker, RestoreCheckProperties props) {
        this.docker = docker;
        this.cfg = props.docker();
        this.physical = props.source().physical();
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
        if (dump.format() == Format.PHYSICAL) {
            return restorePhysical(target, backup, runId);
        }
        List<String> warnings = new ArrayList<>();
        String password = randomPassword();
        long startedAt = System.nanoTime();
        String containerId = null;
        String serverVersion = null;
        try {
            pullIfMissing(target.image());
            if (dump.format() == Format.GZIP) {
                throw new RestoreException(
                        "The dump is still gzip-compressed after unpacking; "
                                + "a backup compressed more than once is not supported");
            }
            Access access = access();
            Created created = createContainer(target, backup.file(), password, runId, access);
            containerId = created.id();
            docker.startContainerCmd(containerId).exec();

            waitUntilReady(containerId, password, target.startupTimeout());
            if (access == Access.EXEC) {
                requireTunnelTools(containerId, password, target.image());
            }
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
            long startupMillis = startupMillis(startedAt, System.nanoTime(), created.copyNanos());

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
            Route route = route(containerId, access, DB);
            String id = containerId;
            return new RestoredDatabase(
                    route.jdbcUrl(),
                    USER,
                    password,
                    () -> {
                        route.close().run();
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

    // ---- physical backups -----------------------------------------------------------------------

    private RestoredDatabase restorePhysical(Target target, BackupHandle backup, String runId) {
        String password = randomPassword();
        long startedAt = System.nanoTime();
        String containerId = null;
        String serverVersion = null;
        try {
            pullIfMissing(target.image());
            Access access = access();
            Created created = createPhysicalContainer(target, backup.file(), runId, access);
            containerId = created.id();
            docker.startContainerCmd(containerId).exec();
            long startupMillis = startupMillis(startedAt, System.nanoTime(), created.copyNanos());

            if (access == Access.EXEC) {
                // before the recovery, which can take hours
                requireTunnelTools(containerId, password, target.image());
            }

            long recoveryStart = System.nanoTime();
            waitUntilRecovered(containerId, password, target.restoreTimeout());
            long restoreMillis = Duration.ofNanos(System.nanoTime() - recoveryStart).toMillis();

            serverVersion = physicalQuery(containerId, password, "show server_version");
            log.info(
                    "Recovery finished; last replayed transaction: {}",
                    physicalQuery(
                            containerId,
                            password,
                            "select coalesce(pg_last_xact_replay_timestamp()::text, 'none')"));
            // the password is hex, so it needs no quoting beyond the literal
            physicalQuery(
                    containerId,
                    password,
                    "alter role \""
                            + physical.user().replace("\"", "\"\"")
                            + "\" password '"
                            + password
                            + "'");

            String id = containerId;
            Route route = route(containerId, access, physical.database());
            return new RestoredDatabase(
                    route.jdbcUrl(),
                    physical.user(),
                    password,
                    () -> {
                        route.close().run();
                        activeContainers.remove(id);
                        removeContainer(id);
                    },
                    startupMillis,
                    restoreMillis,
                    serverVersion,
                    List.of());
        } catch (RestoreException e) {
            cleanupAfterFailure(containerId);
            throw e;
        } catch (Exception e) {
            cleanupAfterFailure(containerId);
            throw new RestoreException(describe(e), 0, serverVersion, List.of(), e);
        }
    }

    private Created createPhysicalContainer(
            Target target, Path backupFile, String runId, Access access)
            throws IOException, InterruptedException {
        List<String> args = new ArrayList<>();
        for (String setting : PHYSICAL_SETTINGS) {
            args.addAll(List.of("-c", setting));
        }
        if (physical.targetTime() != null) {
            args.addAll(
                    List.of(
                            "-c",
                            "recovery_target_time=" + TARGET_TIME.format(physical.targetTime())));
        }
        args.addAll(target.serverArgs());

        List<String> entrypoint = List.of("bash", "-c", PHYSICAL_SCRIPT, "pgrc-physical");
        Map<String, Path> files = new LinkedHashMap<>();
        files.put(BACKUP_PATH, backupFile);
        files.put(WAL_PATH, physical.walPath());
        Predicate<String> neededWal =
                cfg.backupTransfer() == BackupTransfer.MOUNT
                        ? name -> true
                        : WalSelection.neededFor(backupFile);
        return createWithFiles(
                containerCommand(target, runId, access).withEntrypoint(entrypoint).withCmd(args),
                files,
                neededWal,
                target.restoreTimeout());
    }

    /** Waits until Postgres has replayed the WAL and left recovery. */
    private void waitUntilRecovered(String containerId, String password, Duration timeout)
            throws InterruptedException {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            InspectContainerResponse info = docker.inspectContainerCmd(containerId).exec();
            if (!Boolean.TRUE.equals(info.getState().getRunning())) {
                throw new RestoreException("Recovery failed: " + logTail(containerId));
            }
            try {
                ExecResult r =
                        exec(
                                containerId,
                                password,
                                Duration.ofSeconds(15),
                                socketPsql("select pg_is_in_recovery()"));
                if (r.exitCode() == 0 && r.stdout().trim().equals("f")) {
                    return;
                }
            } catch (ConflictException | NotFoundException e) {
                // the server stopped after the state was read; the next round reports why
                log.debug("The container stopped during the recovery: {}", e.getMessage());
            }
            Thread.sleep(500);
        }
        throw new RestoreException(
                "Recovery did not finish within " + timeout + ": " + logTail(containerId));
    }

    private String physicalQuery(String containerId, String password, String sql) {
        ExecResult r = exec(containerId, password, Duration.ofSeconds(30), socketPsql(sql));
        if (r.exitCode() != 0) {
            throw new RestoreException("Query failed: " + r.errorSummary());
        }
        return r.stdout().trim();
    }

    /** psql over the local socket, which the generated pg_hba.conf trusts. */
    private String[] socketPsql(String sql) {
        return new String[] {
            "psql",
            "-U",
            physical.user(),
            "-d",
            physical.database(),
            "-v",
            "ON_ERROR_STOP=1",
            "-tAc",
            sql
        };
    }

    // ---- container lifecycle ------------------------------------------------------------------

    private Created createContainer(
            Target target, Path backupFile, String password, String runId, Access access)
            throws IOException, InterruptedException {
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
        // without a network the image's own setting is read, so that the added flag does not lose
        // it
        String initdbArgs =
                access == Access.EXEC
                        ? tunnelInitdbArgs(imageEnv(target.image()), target.initdbArgs())
                        : target.initdbArgs();
        if (initdbArgs != null && !initdbArgs.isBlank()) {
            env.add("POSTGRES_INITDB_ARGS=" + initdbArgs);
        }

        return createWithFiles(
                containerCommand(target, runId, access).withEnv(env).withCmd(cmd),
                Map.of(BACKUP_PATH, backupFile),
                name -> true,
                target.restoreTimeout());
    }

    /** A created container and how long copying files into it took. */
    private record Created(String id, long copyNanos) {}

    /** Time to a ready server; copying the backup grows with its size, so it is not included. */
    static long startupMillis(long startedAt, long now, long copyNanos) {
        return Duration.ofNanos(now - startedAt - copyNanos).toMillis();
    }

    /**
     * Creates the container and makes the files available at the given paths, read-only mounted or
     * copied. The container is registered as active; it is removed again if the files cannot be
     * provided.
     */
    private Created createWithFiles(
            CreateContainerCmd create,
            Map<String, Path> files,
            Predicate<String> inDirectory,
            Duration copyTimeout)
            throws IOException, InterruptedException {
        boolean mount = cfg.backupTransfer() == BackupTransfer.MOUNT;
        if (mount) {
            create.getHostConfig()
                    .withBinds(
                            files.entrySet().stream()
                                    .map(f ->
                                            new Bind(
                                                    f.getValue().toAbsolutePath().toString(),
                                                    new Volume(f.getKey()),
                                                    AccessMode.ro))
                                    .toArray(Bind[]::new));
        }
        String id = create.exec().getId();
        activeContainers.add(id);
        boolean ready = false;
        try {
            long copyNanos = 0;
            if (!mount) {
                long copyStart = System.nanoTime();
                ContainerFiles.copy(docker, id, files, inDirectory, copyTimeout);
                copyNanos = System.nanoTime() - copyStart;
                log.info(
                        "Copied the backup into the container in {} ms",
                        Duration.ofNanos(copyNanos).toMillis());
            }
            ready = true;
            return new Created(id, copyNanos);
        } finally {
            if (!ready) {
                cleanupAfterFailure(id);
            }
        }
    }

    /** The parts every throwaway container shares: name, labels, port and shared memory. */
    private CreateContainerCmd containerCommand(Target target, String runId, Access access) {
        HostConfig host = HostConfig.newHostConfig().withShmSize(target.shmSize().toBytes());
        ExposedPort pg = ExposedPort.tcp(5432);
        if (access == Access.EXEC) {
            // the restored data is real: nothing in this container can send it anywhere
            host.withNetworkMode("none");
        } else if (access == Access.PUBLISHED_PORT) {
            host.withPortBindings(new PortBinding(Ports.Binding.bindIp("127.0.0.1"), pg));
        }
        return docker.createContainerCmd(target.image())
                .withName("pgrc-" + runId + "-" + sanitize(target.name()))
                .withLabels(Map.of(LABEL, "true", LABEL_RUN, runId, LABEL_TARGET, target.name()))
                .withExposedPorts(pg)
                .withHostConfig(host);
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

    /** How JDBC gets to the database; without a network there is only one way. */
    private enum Access {
        EXEC,
        PUBLISHED_PORT,
        CONTAINER_IP
    }

    private Access access() {
        if (cfg.network() == Network.NONE) {
            return Access.EXEC;
        }
        boolean containerIp =
                switch (cfg.connectMode()) {
                    case CONTAINER_IP -> true;
                    case PUBLISHED_PORT -> false;
                    case AUTO -> Files.exists(Path.of("/.dockerenv"));
                };
        return containerIp ? Access.CONTAINER_IP : Access.PUBLISHED_PORT;
    }

    /** Where JDBC connects to, and how to shut that way again. */
    private record Route(String jdbcUrl, Runnable close) {}

    private Route route(String containerId, Access access, String database) throws IOException {
        if (access == Access.EXEC) {
            ExecTunnel tunnel = ExecTunnel.open(docker, containerId);
            return new Route(jdbcUrlAt("127.0.0.1", tunnel.port(), database), tunnel::close);
        }
        InspectContainerResponse info = docker.inspectContainerCmd(containerId).exec();
        if (access == Access.PUBLISHED_PORT) {
            Ports.Binding[] bindings =
                    info.getNetworkSettings().getPorts().getBindings().get(ExposedPort.tcp(5432));
            if (bindings == null || bindings.length == 0) {
                throw new RestoreException("Docker did not publish the Postgres port");
            }
            return new Route(
                    jdbcUrlAt("127.0.0.1", bindings[0].getHostPortSpec(), database), () -> {});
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
        return new Route(jdbcUrlAt(ip, 5432, database), () -> {});
    }

    private static String jdbcUrlAt(String host, Object port, String database) {
        return "jdbc:postgresql://" + host + ":" + port + "/" + encode(database);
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

    private String[] imageEnv(String image) {
        var config = docker.inspectImageCmd(image).exec().getConfig();
        return config == null || config.getEnv() == null ? new String[0] : config.getEnv();
    }

    /**
     * The {@code initdb} arguments of a container without a network. JDBC arrives from 127.0.0.1
     * there, which the image would otherwise trust, so whoever reaches the local end of the tunnel
     * would get in without the password. The flag comes last: it wins over {@code -A} and {@code
     * --auth} given by the user or the image.
     */
    static String tunnelInitdbArgs(String[] imageEnv, String targetArgs) {
        String own = targetArgs;
        Integer major = null;
        for (String entry : imageEnv) {
            if (entry.startsWith("PG_MAJOR=")) {
                major = parseMajor(entry.substring("PG_MAJOR=".length()));
            } else if (entry.startsWith("POSTGRES_INITDB_ARGS=")
                    && (targetArgs == null || targetArgs.isBlank())) {
                own = entry.substring("POSTGRES_INITDB_ARGS=".length());
            }
        }
        // SCRAM exists since PostgreSQL 10
        String auth = "--auth-host=" + (major != null && major < 10 ? "md5" : "scram-sha-256");
        return own == null || own.isBlank() ? auth : own + " " + auth;
    }

    /** Fails early and readably when {@link ExecTunnel} cannot work in this image. */
    private void requireTunnelTools(String containerId, String password, String image) {
        boolean usable;
        try {
            usable =
                    exec(
                                            containerId,
                                            password,
                                            Duration.ofSeconds(30),
                                            "bash",
                                            "-c",
                                            "command -v dd && id -u postgres")
                                    .exitCode()
                            == 0;
        } catch (RuntimeException e) {
            log.debug("Could not look for bash and dd: {}", e.getMessage());
            usable = false;
        }
        // a container that has already stopped is reported by whoever waits for it
        if (!usable
                && Boolean.TRUE.equals(
                        docker.inspectContainerCmd(containerId).exec().getState().getRunning())) {
            throw new RestoreException(
                    "The image "
                            + image
                            + " lacks bash, dd or the postgres user, which are needed to reach a"
                            + " database without a network; use another image or set"
                            + " docker.network: bridge");
        }
    }

    private static Integer parseMajor(String version) {
        return DumpHeaderReader.majorOf(version);
    }

    private static String encode(String database) {
        return URLEncoder.encode(database, StandardCharsets.UTF_8).replace("+", "%20");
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
