package pl.coderion.pgrestorecheck.restore;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.Predicate;
import java.util.zip.GZIPOutputStream;

import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class WalSelectionTest {

    private static final String LABEL =
            "START WAL LOCATION: 0/5000028 (file 000000010000000000000005)\n";

    @TempDir Path tmp;

    private Path baseBackup(boolean gzip, String entryName, String content) throws IOException {
        Path file = tmp.resolve("base.tar");
        OutputStream out = Files.newOutputStream(file);
        try (var tar = new TarArchiveOutputStream(gzip ? new GZIPOutputStream(out) : out)) {
            byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
            var entry = new TarArchiveEntry(entryName);
            entry.setSize(bytes.length);
            tar.putArchiveEntry(entry);
            tar.write(bytes);
            tar.closeArchiveEntry();
        }
        return file;
    }

    @Test
    void keepsWhatWasWrittenSinceTheBackupStarted() throws Exception {
        for (boolean gzip : new boolean[] {false, true}) {
            Predicate<String> needed =
                    WalSelection.neededFor(baseBackup(gzip, "backup_label", LABEL));

            assertThat(needed)
                    .accepts(
                            "000000010000000000000005",
                            "000000010000000000000005.gz",
                            "000000020000000000000006",
                            "000000010000000100000000",
                            "00000002.history")
                    .rejects(
                            "000000010000000000000004",
                            "000000010000000000000004.gz",
                            "000000020000000000000001");
        }
    }

    @Test
    void keepsEverythingWhenTheStartCannotBeRead() throws Exception {
        String old = "000000010000000000000001";

        assertThat(WalSelection.neededFor(baseBackup(false, "PG_VERSION", "16"))).accepts(old);
        assertThat(WalSelection.neededFor(baseBackup(true, "backup_label", "garbage")))
                .accepts(old);
        assertThat(WalSelection.neededFor(Files.writeString(tmp.resolve("junk"), "not a tar file")))
                .accepts(old);
    }
}
