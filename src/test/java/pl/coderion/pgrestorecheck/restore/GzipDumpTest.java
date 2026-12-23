package pl.coderion.pgrestorecheck.restore;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.stream.Stream;
import java.util.zip.GZIPOutputStream;
import java.util.zip.ZipException;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import pl.coderion.pgrestorecheck.restore.DumpInfo.Format;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class GzipDumpTest {

    private static final String SQL =
            "-- Dumped from database version 16.4\nCREATE TABLE t (id int);\n";

    @TempDir Path tmp;

    private static byte[] gzip(String text) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (GZIPOutputStream out = new GZIPOutputStream(bytes)) {
            out.write(text.getBytes(StandardCharsets.UTF_8));
        }
        return bytes.toByteArray();
    }

    @Test
    void unpacksSoThatTheInnerFormatCanBeReadAndCleansUp() throws Exception {
        Path compressed = Files.write(tmp.resolve("shop.sql.gz"), gzip(SQL));
        Path work = tmp.resolve("work");

        try (GzipDump dump = GzipDump.unpack(compressed, work)) {
            assertThat(dump.file()).hasContent(SQL);
            DumpInfo info = DumpHeaderReader.read(dump.file());
            assertThat(info.format()).isEqualTo(Format.PLAIN);
            assertThat(info.sourceMajor()).isEqualTo(16);
        }

        assertEmpty(work);
        assertThat(compressed).exists();
    }

    @Test
    void readsEveryMemberOfAConcatenatedFile() throws Exception {
        ByteArrayOutputStream both = new ByteArrayOutputStream();
        both.writeBytes(gzip("select 1;\n"));
        both.writeBytes(gzip("select 2;\n"));
        Path compressed = Files.write(tmp.resolve("two.sql.gz"), both.toByteArray());

        try (GzipDump dump = GzipDump.unpack(compressed, tmp.resolve("work"))) {
            assertThat(dump.file()).hasContent("select 1;\nselect 2;\n");
        }
    }

    @Test
    void truncatedFileIsRejectedAndLeavesNothingBehind() throws Exception {
        byte[] full = gzip(SQL);
        Path compressed = Files.write(tmp.resolve("cut.gz"), Arrays.copyOf(full, full.length - 6));
        Path work = tmp.resolve("work");

        assertThatThrownBy(() -> GzipDump.unpack(compressed, work))
                .isInstanceOf(EOFException.class);
        assertEmpty(work);
    }

    @Test
    void corruptDataIsRejectedAndLeavesNothingBehind() throws Exception {
        byte[] damaged = gzip(SQL);
        damaged[damaged.length - 8] ^= 0x55; // CRC32 in the trailer
        Path compressed = Files.write(tmp.resolve("bad.gz"), damaged);
        Path work = tmp.resolve("work");

        assertThatThrownBy(() -> GzipDump.unpack(compressed, work))
                .isInstanceOf(ZipException.class);
        assertEmpty(work);
    }

    private static void assertEmpty(Path dir) throws IOException {
        try (Stream<Path> entries = Files.list(dir)) {
            assertThat(entries.toList()).isEmpty();
        }
    }
}
