package pl.coderion.pgrestorecheck.config;

import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.boot.context.properties.bind.Name;
import org.springframework.util.unit.DataSize;

/** Root configuration of the tool, bound from the {@code pg-restore-check} prefix. */
@ConfigurationProperties(prefix = "pg-restore-check")
public record RestoreCheckProperties(
        @DefaultValue("run-once") Mode mode,
        String schedule,
        String scheduleZone,
        @DefaultValue("./reports") Path reportDir,
        @DefaultValue("false") boolean runOnStartup,
        @DefaultValue Source source,
        List<Target> targets,
        List<CheckSpec> checks,
        @Name("notify") @DefaultValue Notify notifications,
        @DefaultValue Metrics metrics,
        @DefaultValue Docker docker,
        @DefaultValue("0") int keepReports,
        @DefaultValue Web web,
        @DefaultValue("false") boolean allowEmpty) {

    public RestoreCheckProperties {
        targets = targets == null ? List.of() : List.copyOf(targets);
        checks = checks == null ? List.of() : List.copyOf(checks);
    }

    /** How the application behaves once started. */
    public enum Mode {
        RUN_ONCE,
        SCHEDULED,
        NONE
    }

    public enum SourceType {
        LOCAL,
        S3,
        HTTP,
        SFTP
    }

    public enum ConnectMode {
        /**
         * Published port on 127.0.0.1 when running on the host, container IP when running in
         * Docker.
         */
        AUTO,
        PUBLISHED_PORT,
        CONTAINER_IP
    }

    /** The network of the throwaway database container. */
    public enum Network {
        /** No network at all; the database is reached through {@code docker exec}. */
        NONE,
        /** Docker's default network; the database is reached as {@link ConnectMode} says. */
        BRIDGE
    }

    /** How the backup gets into the throwaway container. */
    public enum BackupTransfer {
        /** Copied through the Docker API; the daemon does not need to see the tool's paths. */
        COPY,
        /**
         * Bind-mounted read-only; no extra disk space, but the path must be the same for the tool
         * and for the Docker daemon.
         */
        MOUNT
    }

    /** Backup source. Only the fields relevant for the selected {@link SourceType} are used. */
    public record Source(
            SourceType type,
            Duration maxAge,
            // checksum (all sources): literal value, URL of a .sha256 file, or sidecar suffix
            // (local, s3, sftp, http)
            String checksum,
            String checksumUrl,
            String checksumSuffix,
            // local + s3 + sftp
            @DefaultValue("*") String pattern,
            // local
            Path path,
            // s3
            String bucket,
            String prefix,
            String region,
            URI endpoint,
            @DefaultValue("false") boolean pathStyleAccess,
            // sftp (credentials are read from environment variables, never from this file)
            String host,
            @DefaultValue("22") int port,
            String username,
            String remoteDir,
            String privateKeyFileFromEnv,
            String privateKeyPassphraseFromEnv,
            String passwordFromEnv,
            Path knownHostsFile,
            @DefaultValue("false") boolean insecureSkipHostKeyCheck,
            // http
            String url,
            Auth auth,
            @DefaultValue("false") boolean allowInsecureHttp,
            @DefaultValue("50GB") DataSize maxSize,
            @DefaultValue("10s") Duration connectTimeout,
            @DefaultValue("30s") Duration responseTimeout,
            @DefaultValue("2h") Duration downloadTimeout,
            @DefaultValue("3") int maxRetries,
            @DefaultValue("yyyy-MM-dd") String dateFormat,
            @DefaultValue("1") int dateLookbackDays,
            @DefaultValue("(\\d{4}-\\d{2}-\\d{2})") String filenameDateRegex,
            // decryption of encrypted backups (all sources); absent = backups are not encrypted
            Decryption decryption,
            // physical (pg_basebackup) backups; absent = the backup is a logical dump
            Physical physical) {

        /**
         * With neither a type nor an option of a remote source, the backups are local files, by
         * default those in {@code /backups}. A remote source with a forgotten type stays without
         * one, which {@link ConfigValidator} rejects: checking some local file instead would report
         * success for a backup that nobody looked at.
         */
        public Source {
            boolean remoteOptions =
                    Stream.of(
                                            bucket,
                                            prefix,
                                            region,
                                            host,
                                            username,
                                            remoteDir,
                                            privateKeyFileFromEnv,
                                            privateKeyPassphraseFromEnv,
                                            passwordFromEnv,
                                            url)
                                    .anyMatch(v -> v != null && !v.isBlank())
                            || Stream.of(endpoint, knownHostsFile, auth).anyMatch(Objects::nonNull)
                            || pathStyleAccess
                            || insecureSkipHostKeyCheck
                            || allowInsecureHttp;
            if (type == null && !remoteOptions) {
                type = SourceType.LOCAL;
                if (path == null) {
                    path = Path.of("/backups");
                }
            }
        }
    }

    /**
     * Restores a physical base backup and replays archived WAL (point-in-time recovery). The backup
     * of the source is one tar file, as written by {@code pg_basebackup -Ft -X fetch -D -},
     * optionally gzip-compressed.
     *
     * @param walPath directory with the archived WAL segments, plain or {@code .gz}
     * @param database database of the cluster that the checks run against
     * @param user superuser of the cluster
     * @param targetTime recover up to this instant; {@code null} replays all archived WAL
     */
    public record Physical(
            Path walPath,
            String database,
            @DefaultValue("postgres") String user,
            Instant targetTime) {}

    /** Supported encryption tools. */
    public enum DecryptionType {
        AGE
    }

    /**
     * How to decrypt backups that were encrypted before they were stored. The identity (private
     * key) is read from an environment variable, never from the configuration file: either the
     * variable holds the path of an identity file, or the key itself.
     */
    public record Decryption(
            @DefaultValue("age") DecryptionType type,
            String identityFileFromEnv,
            String identityFromEnv,
            @DefaultValue("age") String command,
            @DefaultValue("1h") Duration timeout) {}

    /** Authentication header whose value is read from an environment variable. */
    public record Auth(@DefaultValue("Authorization") String header, String valueFromEnv) {}

    /** A Postgres version (image) the backup is restored into. */
    public record Target(
            String name,
            String image,
            List<String> extensions,
            String initdbArgs,
            List<String> serverArgs,
            @DefaultValue("2m") Duration startupTimeout,
            @DefaultValue("2h") Duration restoreTimeout,
            @DefaultValue("1") int jobs,
            List<String> restoreArgs,
            // size of /dev/shm in the container; Docker's own default of 64MB is too small for
            // parallel queries on larger tables
            @DefaultValue("256MB") DataSize shmSize) {

        public Target {
            extensions = extensions == null ? List.of() : List.copyOf(extensions);
            serverArgs = serverArgs == null ? List.of() : List.copyOf(serverArgs);
            restoreArgs = restoreArgs == null ? List.of() : List.copyOf(restoreArgs);
            if ((name == null || name.isBlank()) && image != null) {
                name = image;
            }
        }
    }

    /**
     * One entry of the {@code checks} list. A single entry may enable several checks (for example a
     * table row count together with a freshness check).
     */
    public record CheckSpec(
            String name,
            String table,
            Long minRows,
            Long maxRows,
            Double maxDropPercent,
            String freshnessColumn,
            Duration freshnessMaxAge,
            String sql,
            String expect,
            Boolean foreignKeys,
            List<String> indexes,
            List<String> constraints) {

        public CheckSpec {
            indexes = indexes == null ? List.of() : List.copyOf(indexes);
            constraints = constraints == null ? List.of() : List.copyOf(constraints);
        }
    }

    public record Notify(
            String googleChatWebhookEnv,
            String slackWebhookEnv,
            Webhook webhook,
            Email email,
            @DefaultValue("false") boolean onSuccess) {}

    /**
     * A generic HTTP endpoint. The first two values name environment variables; plain {@code
     * http://} is refused unless allowed.
     */
    public record Webhook(
            String urlEnv,
            String authorizationEnv,
            @DefaultValue("false") boolean allowInsecureHttp) {}

    /** SMTP delivery. The password is read from the variable named by {@code passwordFromEnv}. */
    public record Email(
            String host,
            Integer port,
            @DefaultValue("STARTTLS") MailSecurity security,
            String username,
            String passwordFromEnv,
            String from,
            List<String> to) {
        public Email {
            to = to == null ? List.of() : List.copyOf(to);
        }
    }

    /** How the SMTP connection is protected. */
    public enum MailSecurity {
        STARTTLS(587),
        TLS(465),
        NONE(25);

        private final int defaultPort;

        MailSecurity(int defaultPort) {
            this.defaultPort = defaultPort;
        }

        public int defaultPort() {
            return defaultPort;
        }
    }

    /**
     * Optional Prometheus metrics. {@code tableRows} lists the tables ({@code schema.table}, a bare
     * name means the {@code public} schema) whose row count is exposed as {@code
     * pg_restore_check_table_rows{target,table}}. Empty by default: a database can have thousands
     * of tables.
     */
    public record Metrics(List<String> tableRows) {
        public Metrics {
            tableRows = tableRows == null ? List.of() : List.copyOf(tableRows);
        }
    }

    /**
     * Optional web UI with the history of runs, served by the same process (scheduled mode only).
     * It reads the report directory; there is no database. Off by default.
     */
    public record Web(
            @DefaultValue("false") boolean enabled,
            @DefaultValue("50") int recentRuns,
            @DefaultValue WebAuth auth) {}

    /**
     * Optional HTTP Basic authentication of the web UI. Off unless {@code enabled} is {@code true};
     * the password is read from the environment variable named by {@code passwordFromEnv}, never
     * from the configuration file.
     */
    public record WebAuth(
            @DefaultValue("false") boolean enabled, String username, String passwordFromEnv) {}

    public record Docker(
            String host,
            @DefaultValue("AUTO") ConnectMode connectMode,
            @DefaultValue("1h") Duration staleContainerAge,
            @DefaultValue("15m") Duration pullTimeout,
            Path workDir,
            @DefaultValue("5m") Duration checkTimeout,
            @DefaultValue("COPY") BackupTransfer backupTransfer,
            @DefaultValue("NONE") Network network) {}
}
