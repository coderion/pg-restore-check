package pl.coderion.pgrestorecheck.restore;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class ContainerFilesTest {

    @TempDir Path tmp;

    /** name to content ("" for directories), in archive order */
    private static Map<String, String> read(byte[] archive) throws IOException {
        Map<String, String> entries = new LinkedHashMap<>();
        try (var tar = new TarArchiveInputStream(new ByteArrayInputStream(archive))) {
            TarArchiveEntry e;
            while ((e = tar.getNextEntry()) != null) {
                assertThat(e.getMode() & 0777).isEqualTo(e.isDirectory() ? 0755 : 0644);
                entries.put(e.getName(), new String(tar.readAllBytes(), StandardCharsets.UTF_8));
            }
        }
        return entries;
    }

    @Test
    void writesAFileAndTheFilesOfADirectoryAtTheirContainerPaths() throws Exception {
        Path backup = Files.writeString(tmp.resolve("shop.dump"), "dump");
        Path wal = Files.createDirectories(tmp.resolve("wal"));
        Files.writeString(wal.resolve("000000010000000000000001"), "segment");
        Files.createDirectories(wal.resolve("subdirectory"));
        Map<String, Path> files = new LinkedHashMap<>();
        files.put("/backup/dump", backup);
        files.put("/wal", wal);
        var out = new ByteArrayOutputStream();

        ContainerFiles.writeTar(files, out);

        assertThat(read(out.toByteArray()))
                .containsExactly(
                        Map.entry("backup/", ""),
                        Map.entry("backup/dump", "dump"),
                        Map.entry("wal/", ""),
                        Map.entry("wal/000000010000000000000001", "segment"));
    }
}
