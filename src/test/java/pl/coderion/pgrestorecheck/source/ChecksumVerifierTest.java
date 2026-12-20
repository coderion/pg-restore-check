package pl.coderion.pgrestorecheck.source;

import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ChecksumVerifierTest {

    private static final String HELLO =
            "2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824";

    @Test
    void computesSha256(@TempDir Path dir) throws Exception {
        Path f = Files.writeString(dir.resolve("a.txt"), "hello");
        assertThat(ChecksumVerifier.sha256(f)).isEqualTo(HELLO);
    }

    @Test
    void parsesCommonFormats() {
        assertThat(ChecksumVerifier.parseExpected(HELLO)).isEqualTo(HELLO);
        assertThat(ChecksumVerifier.parseExpected(HELLO.toUpperCase() + "  db.dump\n"))
                .isEqualTo(HELLO);
        assertThat(ChecksumVerifier.parseExpected("sha256:" + HELLO)).isEqualTo(HELLO);
        assertThat(ChecksumVerifier.parseExpected("SHA256 (db.dump) = " + HELLO)).isEqualTo(HELLO);
    }

    @Test
    void rejectsInvalid() {
        assertThatThrownBy(() -> ChecksumVerifier.parseExpected("not a checksum"))
                .isInstanceOf(BackupSourceException.class);
        assertThatThrownBy(() -> ChecksumVerifier.parseExpected(HELLO + "ab"))
                .isInstanceOf(BackupSourceException.class);
    }
}
