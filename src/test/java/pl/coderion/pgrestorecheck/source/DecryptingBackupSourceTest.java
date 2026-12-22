package pl.coderion.pgrestorecheck.source;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import pl.coderion.pgrestorecheck.TestConfig;
import pl.coderion.pgrestorecheck.config.ConfigValidator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Tests {@link DecryptingBackupSource} with the real {@code age} tools (skipped when they are not
 * installed; the Docker image contains them). All keys are generated for the test.
 */
class DecryptingBackupSourceTest {

    private static final byte[] DATA =
            "PGDMP-fake-backup-content".repeat(40).getBytes(StandardCharsets.UTF_8);
    private static final Instant MODIFIED = Instant.parse("2026-12-20T03:00:00Z");

    @TempDir Path tmp;

    // ---------------------------------------------------------------- helpers

    private static boolean available(String tool) {
        try {
            Process p = new ProcessBuilder(tool, "--version").redirectErrorStream(true).start();
            p.getInputStream().readAllBytes();
            return p.waitFor(20, TimeUnit.SECONDS) && p.exitValue() == 0;
        } catch (IOException | InterruptedException e) {
            return false;
        }
    }

    private static void requireAge() {
        assumeTrue(
                available("age") && available("age-keygen"),
                "age and age-keygen are not installed");
    }

    private static void run(String... cmd) throws Exception {
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertThat(p.waitFor(60, TimeUnit.SECONDS)).isTrue();
        assertThat(p.exitValue()).describedAs(out).isZero();
    }

    /** Generates an identity file and returns it. */
    private Path newIdentity(String name) throws Exception {
        Path file = tmp.resolve(name);
        run("age-keygen", "-o", file.toString());
        return file;
    }

    private static String publicKey(Path identity) throws IOException {
        return Files.readAllLines(identity).stream()
                .filter(l -> l.toLowerCase().startsWith("# public key:"))
                .map(l -> l.substring(l.indexOf(':') + 1).strip())
                .findFirst()
                .orElseThrow();
    }

    private Path encrypt(Path identity, String name) throws Exception {
        Path plain = tmp.resolve(name + ".plain");
        Files.write(plain, DATA);
        Path encrypted = tmp.resolve(name);
        run("age", "-r", publicKey(identity), "-o", encrypted.toString(), plain.toString());
        return encrypted;
    }

    private static final class StubSource implements BackupSource {
        final Path file;
        final String sha;
        final AtomicInteger fetches = new AtomicInteger();
        final AtomicBoolean closed = new AtomicBoolean();

        StubSource(Path file, String sha) {
            this.file = file;
            this.sha = sha;
        }

        @Override
        public String type() {
            return "stub";
        }

        @Override
        public BackupHandle fetch() {
            fetches.incrementAndGet();
            try {
                var md =
                        new BackupMetadata(
                                file.getFileName().toString(), Files.size(file), MODIFIED, sha);
                return new BackupHandle(file, md, null, () -> closed.set(true));
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    private Path work() throws IOException {
        return Files.createDirectories(tmp.resolve("work"));
    }

    private DecryptingBackupSource decrypting(
            StubSource stub, Map<String, Object> decryption, Function<String, String> env)
            throws IOException {
        Map<String, Object> p = new HashMap<>();
        p.put("pg-restore-check.source.type", "local");
        p.put("pg-restore-check.source.path", tmp.toString());
        decryption.forEach((k, v) -> p.put("pg-restore-check.source.decryption." + k, v));
        var cfg = TestConfig.bind(p).source().decryption();
        return new DecryptingBackupSource(stub, cfg, work(), env);
    }

    private long leftovers() throws IOException {
        try (Stream<Path> s = Files.list(work())) {
            return s.count();
        }
    }

    // ------------------------------------------------------------------ tests

    @Test
    void decryptsWithAnIdentityFileAndCleansUpOnClose() throws Exception {
        requireAge();
        Path identity = newIdentity("id.txt");
        var stub = new StubSource(encrypt(identity, "db.backup.age"), null);
        var source =
                decrypting(
                        stub,
                        Map.of("identity-file-from-env", "AGE_IDENTITY_FILE"),
                        name -> "AGE_IDENTITY_FILE".equals(name) ? identity.toString() : null);

        Path plain;
        try (BackupHandle handle = source.fetch()) {
            plain = handle.file();
            assertThat(Files.readAllBytes(plain)).isEqualTo(DATA);
            assertThat(handle.metadata().name()).isEqualTo("db.backup.age");
            assertThat(handle.metadata().lastModified()).isEqualTo(MODIFIED);
            assertThat(stub.closed).isFalse();
        }

        assertThat(plain).doesNotExist();
        assertThat(stub.closed).isTrue();
        assertThat(leftovers()).isZero();
    }

    @Test
    void decryptsWithTheKeyPassedThroughTheEnvironment() throws Exception {
        requireAge();
        Path identity = newIdentity("id.txt");
        String key = Files.readString(identity);
        var stub = new StubSource(encrypt(identity, "db.backup.age"), null);
        var source =
                decrypting(
                        stub,
                        Map.of("identity-from-env", "AGE_IDENTITY"),
                        name -> "AGE_IDENTITY".equals(name) ? key : null);

        try (BackupHandle handle = source.fetch()) {
            assertThat(Files.readAllBytes(handle.file())).isEqualTo(DATA);
        }
        assertThat(leftovers()).isZero();
    }

    @Test
    void aWrongKeyFailsWithoutLeakingItAndLeavesNothingBehind() throws Exception {
        requireAge();
        Path right = newIdentity("right.txt");
        Path wrong = newIdentity("wrong.txt");
        String wrongKey = Files.readString(wrong);
        String secretLine =
                Files.readAllLines(wrong).stream()
                        .filter(l -> l.startsWith("AGE-SECRET-KEY-"))
                        .findFirst()
                        .orElseThrow();
        var stub = new StubSource(encrypt(right, "db.backup.age"), null);
        var source =
                decrypting(
                        stub,
                        Map.of("identity-from-env", "AGE_IDENTITY"),
                        name -> "AGE_IDENTITY".equals(name) ? wrongKey : null);

        assertThatThrownBy(source::fetch)
                .isInstanceOf(BackupSourceException.class)
                .hasMessageContaining("Decryption failed")
                .hasMessageContaining("no identity matched")
                .satisfies(e -> assertThat(e.getMessage()).doesNotContain(secretLine));
        assertThat(stub.closed).isTrue();
        assertThat(leftovers()).isZero();
    }

    @Test
    void anUnencryptedFileIsReportedAsADecryptionFailure() throws Exception {
        requireAge();
        Path identity = newIdentity("id.txt");
        Path notEncrypted = tmp.resolve("plain.dump");
        Files.write(notEncrypted, DATA);
        var source =
                decrypting(
                        new StubSource(notEncrypted, null),
                        Map.of("identity-file-from-env", "AGE_IDENTITY_FILE"),
                        name -> identity.toString());

        assertThatThrownBy(source::fetch)
                .isInstanceOf(BackupSourceException.class)
                .hasMessageContaining("Decryption failed");
        assertThat(leftovers()).isZero();
    }

    @Test
    void theChecksumOfTheEncryptedFileIsVerifiedBeforeDecrypting() throws Exception {
        requireAge();
        Path identity = newIdentity("id.txt");
        Path encrypted = encrypt(identity, "db.backup.age");
        String good = ChecksumVerifier.sha256(encrypted);
        Function<String, String> env = name -> identity.toString();
        var cfg = Map.<String, Object>of("identity-file-from-env", "AGE_IDENTITY_FILE");

        try (BackupHandle handle = decrypting(new StubSource(encrypted, good), cfg, env).fetch()) {
            assertThat(Files.readAllBytes(handle.file())).isEqualTo(DATA);
            // verified against the encrypted file, so the decrypted handle carries no expectation
            assertThat(handle.metadata().expectedSha256()).isNull();
        }

        var bad = new StubSource(encrypted, "0".repeat(64));
        assertThatThrownBy(() -> decrypting(bad, cfg, env).fetch())
                .isInstanceOf(BackupSourceException.class)
                .hasMessageContaining("Checksum mismatch")
                .hasMessageContaining("encrypted backup");
        assertThat(bad.closed).isTrue();
        assertThat(leftovers()).isZero();
    }

    @Test
    void aMissingVariableFailsBeforeAnythingIsDownloaded() throws Exception {
        var stub = new StubSource(tmp.resolve("whatever"), null);
        var source =
                decrypting(
                        stub, Map.of("identity-file-from-env", "AGE_IDENTITY_FILE"), name -> null);

        assertThatThrownBy(source::fetch)
                .isInstanceOf(BackupSourceException.class)
                .hasMessageContaining("Environment variable AGE_IDENTITY_FILE")
                .hasMessageContaining("is not set");
        assertThat(stub.fetches).hasValue(0);
    }

    @Test
    void aMissingIdentityFileIsReportedWithoutItsPath() throws Exception {
        Path missing = tmp.resolve("no-such-identity.txt");
        var source =
                decrypting(
                        new StubSource(tmp.resolve("whatever"), null),
                        Map.of("identity-file-from-env", "AGE_IDENTITY_FILE"),
                        name -> missing.toString());

        assertThatThrownBy(source::fetch)
                .isInstanceOf(BackupSourceException.class)
                .hasMessageContaining("does not exist")
                .satisfies(e -> assertThat(e.getMessage()).doesNotContain("no-such-identity"));
    }

    @Test
    void aMissingAgeExecutableGivesAHelpfulMessage() throws Exception {
        Path file = tmp.resolve("db.backup.age");
        Files.write(file, DATA);
        var stub = new StubSource(file, null);
        var source =
                decrypting(
                        stub,
                        Map.of(
                                "identity-from-env",
                                "AGE_IDENTITY",
                                "command",
                                "definitely-not-an-installed-age-tool"),
                        name -> "AGE-SECRET-KEY-1FAKEFAKEFAKEFAKE");

        assertThatThrownBy(source::fetch)
                .isInstanceOf(BackupSourceException.class)
                .hasMessageContaining("Could not run the age executable")
                .hasMessageContaining("definitely-not-an-installed-age-tool");
        assertThat(stub.closed).isTrue();
        assertThat(leftovers()).isZero();
    }

    @Test
    void configurationNeedsExactlyOneIdentityVariable() {
        Function<Map<String, Object>, List<String>> problems =
                decryption -> {
                    Map<String, Object> p = new HashMap<>();
                    p.put("pg-restore-check.source.type", "local");
                    p.put("pg-restore-check.source.path", tmp.toString());
                    p.put("pg-restore-check.targets[0].image", "postgres:16");
                    decryption.forEach(
                            (k, v) -> p.put("pg-restore-check.source.decryption." + k, v));
                    return ConfigValidator.findProblems(TestConfig.bind(p));
                };

        assertThat(problems.apply(Map.of("type", "age")))
                .anyMatch(s -> s.contains("exactly one of identity-file-from-env"));
        assertThat(
                        problems.apply(
                                Map.of(
                                        "identity-file-from-env", "A",
                                        "identity-from-env", "B")))
                .anyMatch(s -> s.contains("exactly one of identity-file-from-env"));
        assertThat(problems.apply(Map.of("identity-from-env", "AGE_IDENTITY")))
                .noneMatch(s -> s.contains("decryption"));
    }
}
