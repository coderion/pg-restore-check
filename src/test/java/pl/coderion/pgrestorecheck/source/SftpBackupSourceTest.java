package pl.coderion.pgrestorecheck.source;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.time.Instant;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import org.apache.sshd.common.config.keys.KeyUtils;
import org.apache.sshd.common.config.keys.PublicKeyEntry;
import org.apache.sshd.common.file.virtualfs.VirtualFileSystemFactory;
import org.apache.sshd.server.SshServer;
import org.apache.sshd.server.keyprovider.SimpleGeneratorHostKeyProvider;
import org.apache.sshd.sftp.server.SftpSubsystemFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import pl.coderion.pgrestorecheck.TestConfig;
import pl.coderion.pgrestorecheck.config.ConfigValidator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Runs {@link SftpBackupSource} against an embedded Apache MINA SSHD server (no Docker). */
class SftpBackupSourceTest {

    private static final String PASSWORD = "s3cr3t-sftp-password";
    private static final byte[] DATA =
            "PGDMP-fake-backup-content".repeat(20).getBytes(StandardCharsets.UTF_8);

    @TempDir Path tmp;

    private SshServer server;
    private Path backups;
    private Path work;
    private Path knownHosts;
    private Path clientKeyFile;
    private KeyPair clientKey;

    @BeforeEach
    void startServer() throws Exception {
        Path root = Files.createDirectory(tmp.resolve("root"));
        backups = Files.createDirectory(root.resolve("backups"));
        work = Files.createDirectory(tmp.resolve("work"));

        KeyPairGenerator gen = KeyPairGenerator.getInstance("RSA");
        gen.initialize(2048);
        clientKey = gen.generateKeyPair();
        clientKeyFile = tmp.resolve("id_rsa");
        Files.writeString(
                clientKeyFile,
                "-----BEGIN PRIVATE KEY-----\n"
                        + Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.US_ASCII))
                                .encodeToString(clientKey.getPrivate().getEncoded())
                        + "\n-----END PRIVATE KEY-----\n");

        SimpleGeneratorHostKeyProvider hostKeys =
                new SimpleGeneratorHostKeyProvider(tmp.resolve("host.key"));
        hostKeys.setAlgorithm("EC");
        hostKeys.setKeySize(256);

        server = SshServer.setUpDefaultServer();
        server.setHost("127.0.0.1");
        server.setPort(0);
        server.setKeyPairProvider(hostKeys);
        server.setSubsystemFactories(List.of(new SftpSubsystemFactory.Builder().build()));
        server.setFileSystemFactory(new VirtualFileSystemFactory(root));
        server.setPasswordAuthenticator(
                (user, password, session) -> "backup".equals(user) && PASSWORD.equals(password));
        server.setPublickeyAuthenticator((user, key, session) ->
                "backup".equals(user) && KeyUtils.compareKeys(key, clientKey.getPublic()));
        server.start();

        // trust exactly the key of this server
        KeyPair hostKey = hostKeys.loadKeys(null).iterator().next();
        knownHosts = tmp.resolve("known_hosts");
        Files.writeString(
                knownHosts,
                "[127.0.0.1]:"
                        + server.getPort()
                        + " "
                        + PublicKeyEntry.toString(hostKey.getPublic())
                        + "\n");
    }

    @AfterEach
    void stopServer() throws Exception {
        server.stop(true);
    }

    private Path backup(String name, byte[] content, Instant modified) throws Exception {
        Path file = backups.resolve(name);
        Files.write(file, content);
        Files.setLastModifiedTime(file, FileTime.from(modified));
        return file;
    }

    private SftpBackupSource source(Map<String, Object> extra, Function<String, String> env) {
        Map<String, Object> p = new HashMap<>();
        p.put("pg-restore-check.source.type", "sftp");
        p.put("pg-restore-check.source.host", "127.0.0.1");
        p.put("pg-restore-check.source.port", String.valueOf(server.getPort()));
        p.put("pg-restore-check.source.username", "backup");
        p.put("pg-restore-check.source.remote-dir", "/backups");
        p.put("pg-restore-check.source.password-from-env", "SFTP_PASSWORD");
        p.put("pg-restore-check.source.known-hosts-file", knownHosts.toString());
        p.put("pg-restore-check.source.max-retries", "0");
        p.put("pg-restore-check.source.connect-timeout", "5s");
        p.put("pg-restore-check.source.response-timeout", "10s");
        p.putAll(extra);
        return new SftpBackupSource(TestConfig.bind(p).source(), work, env);
    }

    private SftpBackupSource source(Map<String, Object> extra) {
        return source(
                extra,
                name ->
                        switch (name) {
                            case "SFTP_PASSWORD" -> PASSWORD;
                            case "SFTP_KEY" -> clientKeyFile.toString();
                            default -> null;
                        });
    }

    private void assertWorkDirEmpty() throws Exception {
        try (var s = Files.list(work)) {
            assertThat(s).isEmpty();
        }
    }

    @Test
    void downloadsTheNewestMatchingFileAndItsChecksum() throws Exception {
        backup(
                "db-old.dump",
                "old".getBytes(StandardCharsets.UTF_8),
                Instant.parse("2026-12-01T10:00:00Z"));
        Path newest = backup("db-new.dump", DATA, Instant.parse("2026-12-20T03:00:00Z"));
        Files.writeString(
                backups.resolve("db-new.dump.sha256"),
                ChecksumVerifier.sha256(newest) + "  db-new.dump\n");
        // newer than the dump, but not a backup: must be ignored by the pattern
        backup(
                "notes.txt",
                "x".getBytes(StandardCharsets.UTF_8),
                Instant.parse("2026-12-21T00:00:00Z"));

        try (BackupHandle handle =
                source(
                                Map.of(
                                        "pg-restore-check.source.pattern", "*.dump",
                                        "pg-restore-check.source.checksum-suffix", ".sha256"))
                        .fetch()) {
            assertThat(handle.metadata().name()).isEqualTo("db-new.dump");
            assertThat(handle.metadata().sizeBytes()).isEqualTo(DATA.length);
            assertThat(handle.metadata().lastModified())
                    .isEqualTo(Instant.parse("2026-12-20T03:00:00Z"));
            assertThat(handle.metadata().expectedSha256())
                    .isEqualTo(ChecksumVerifier.sha256(newest));
            assertThat(Files.readAllBytes(handle.file())).isEqualTo(DATA);
        }
        assertWorkDirEmpty();
    }

    @Test
    void sidecarFilesAreNeverPickedAsTheBackup() throws Exception {
        backup("db.dump", DATA, Instant.parse("2026-12-20T03:00:00Z"));
        // the sidecar is newer than the dump and matches the "*" pattern
        Files.writeString(backups.resolve("db.dump.sha256"), "0".repeat(64));

        try (BackupHandle handle =
                source(Map.of("pg-restore-check.source.checksum-suffix", ".sha256")).fetch()) {
            assertThat(handle.metadata().name()).isEqualTo("db.dump");
        }
    }

    @Test
    void authenticatesWithAPrivateKey() throws Exception {
        backup("db.dump", DATA, Instant.parse("2026-12-20T03:00:00Z"));

        try (BackupHandle handle =
                source(
                                Map.of(
                                        "pg-restore-check.source.private-key-file-from-env",
                                                "SFTP_KEY",
                                        "pg-restore-check.source.password-from-env", ""))
                        .fetch()) {
            assertThat(Files.readAllBytes(handle.file())).isEqualTo(DATA);
        }
    }

    @Test
    void rejectsAServerWhoseKeyIsNotInKnownHosts() throws Exception {
        backup("db.dump", DATA, Instant.parse("2026-12-20T03:00:00Z"));
        Files.writeString(knownHosts, "");

        assertThatThrownBy(() -> source(Map.of()).fetch())
                .isInstanceOf(BackupSourceException.class)
                .hasMessageContaining("host key")
                .hasMessageContaining("not trusted")
                .hasMessageContaining("SHA256:");
        assertWorkDirEmpty();
    }

    @Test
    void canSkipHostKeyCheckOnlyWhenAskedExplicitly() throws Exception {
        backup("db.dump", DATA, Instant.parse("2026-12-20T03:00:00Z"));
        Files.writeString(knownHosts, "");

        try (BackupHandle handle =
                source(Map.of("pg-restore-check.source.insecure-skip-host-key-check", "true"))
                        .fetch()) {
            assertThat(handle.metadata().name()).isEqualTo("db.dump");
        }
    }

    @Test
    void reportsAWrongPasswordWithoutLeakingIt() throws Exception {
        backup("db.dump", DATA, Instant.parse("2026-12-20T03:00:00Z"));

        assertThatThrownBy(() -> source(Map.of(), name -> "not-the-password").fetch())
                .isInstanceOf(BackupSourceException.class)
                .hasMessageContaining("authentication failed")
                .hasMessageContaining("backup")
                .message()
                .doesNotContain("not-the-password")
                .doesNotContain(PASSWORD);
    }

    @Test
    void failsWhenNoFileMatchesThePattern() {
        assertThatThrownBy(
                        () -> source(Map.of("pg-restore-check.source.pattern", "*.dump")).fetch())
                .isInstanceOf(BackupSourceException.class)
                .hasMessageContaining("No file matching '*.dump'");
    }

    @Test
    void refusesFilesLargerThanMaxSize() throws Exception {
        backup("db.dump", DATA, Instant.parse("2026-12-20T03:00:00Z"));

        assertThatThrownBy(() -> source(Map.of("pg-restore-check.source.max-size", "100B")).fetch())
                .isInstanceOf(BackupSourceException.class)
                .hasMessageContaining("larger than max-size");
        assertWorkDirEmpty();
    }

    @Test
    void failsClearlyWhenTheCredentialVariableIsNotSet() throws Exception {
        backup("db.dump", DATA, Instant.parse("2026-12-20T03:00:00Z"));

        assertThatThrownBy(() -> source(Map.of(), name -> null).fetch())
                .isInstanceOf(BackupSourceException.class)
                .hasMessageContaining("Environment variable SFTP_PASSWORD is not set");
    }

    @Test
    void configurationRequiresHostCredentialsAndKnownHosts() {
        var props =
                TestConfig.bind(
                        Map.of(
                                "pg-restore-check.source.type", "sftp",
                                "pg-restore-check.source.host", "backup.example.com"));

        assertThat(ConfigValidator.findProblems(props))
                .anyMatch(s -> s.contains("source.username"))
                .anyMatch(s -> s.contains("source.remote-dir"))
                .anyMatch(s -> s.contains("private-key-file-from-env or password-from-env"))
                .anyMatch(s -> s.contains("known-hosts-file"));
    }
}
