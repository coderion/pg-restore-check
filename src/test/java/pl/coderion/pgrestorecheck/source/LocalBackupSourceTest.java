package pl.coderion.pgrestorecheck.source;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import pl.coderion.pgrestorecheck.TestConfig;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LocalBackupSourceTest {

    private static LocalBackupSource source(Path dir, String pattern, Map<String, Object> extra) {
        Map<String, Object> p =
                new HashMap<>(
                        Map.of(
                                "pg-restore-check.source.type",
                                "local",
                                "pg-restore-check.source.path",
                                dir.toString(),
                                "pg-restore-check.source.pattern",
                                pattern));
        p.putAll(extra);
        return new LocalBackupSource(TestConfig.bind(p).source());
    }

    private static Path file(Path dir, String name, String content, Instant mtime)
            throws Exception {
        Path f = Files.writeString(dir.resolve(name), content);
        Files.setLastModifiedTime(f, FileTime.from(mtime));
        return f;
    }

    @Test
    void picksNewestByModificationTime(@TempDir Path dir) throws Exception {
        Instant now = Instant.now();
        file(dir, "db-old.dump", "1", now.minusSeconds(7200));
        file(dir, "db-new.dump", "22", now.minusSeconds(60));
        file(dir, "db-mid.dump", "333", now.minusSeconds(3600));
        file(dir, "notes.txt", "x", now);

        try (BackupHandle h = source(dir, "*.dump", Map.of()).fetch()) {
            assertThat(h.metadata().name()).isEqualTo("db-new.dump");
            assertThat(h.metadata().sizeBytes()).isEqualTo(2);
            assertThat(h.metadata().lastModified())
                    .isCloseTo(
                            now.minusSeconds(60),
                            org.assertj.core.api.Assertions.within(
                                    2, java.time.temporal.ChronoUnit.SECONDS));
        }
    }

    @Test
    void supportsRegexPatterns(@TempDir Path dir) throws Exception {
        Instant now = Instant.now();
        file(dir, "prod-1.dump", "a", now.minusSeconds(100));
        file(dir, "test-2.dump", "b", now);
        try (BackupHandle h = source(dir, "regex:prod-\\d+\\.dump", Map.of()).fetch()) {
            assertThat(h.metadata().name()).isEqualTo("prod-1.dump");
        }
    }

    @Test
    void failsWhenNothingMatches(@TempDir Path dir) throws Exception {
        file(dir, "a.txt", "x", Instant.now());
        assertThatThrownBy(() -> source(dir, "*.dump", Map.of()).fetch())
                .isInstanceOf(BackupSourceException.class)
                .hasMessageContaining("No file matching");
    }

    @Test
    void neverDeletesTheOriginalAndReadsSidecarChecksum(@TempDir Path dir) throws Exception {
        Path f = file(dir, "db.dump", "hello", Instant.now());
        Files.writeString(
                dir.resolve("db.dump.sha256"),
                "2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824  db.dump\n");
        try (BackupHandle h =
                source(dir, "*", Map.of("pg-restore-check.source.checksum-suffix", ".sha256"))
                        .fetch()) {
            assertThat(h.metadata().name())
                    .isEqualTo("db.dump"); // the sidecar itself is not a candidate
            assertThat(h.metadata().expectedSha256()).startsWith("2cf24dba");
        }
        assertThat(f).exists();
    }
}
