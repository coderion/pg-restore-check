package pl.coderion.pgrestorecheck.restore;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import pl.coderion.pgrestorecheck.restore.DumpInfo.Format;

import static org.assertj.core.api.Assertions.assertThat;

class DumpHeaderReaderTest {

    /** Writes a pg_dump custom format header the way pg_dump 16+ (archive version 1.15) does. */
    private static byte[] customHeader(String serverVersion, String dumpVersion) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        o.writeBytes("PGDMP".getBytes(StandardCharsets.US_ASCII));
        o.write(1);
        o.write(15);
        o.write(0);
        o.write(4); // int size
        o.write(8); // offset size
        o.write(1); // format custom
        o.write(0); // compression algorithm
        for (int i = 0; i < 7; i++) {
            writeInt(o, i + 1);
        }
        writeString(o, "appdb");
        writeString(o, serverVersion);
        writeString(o, dumpVersion);
        writeInt(o, 0);
        return o.toByteArray();
    }

    private static void writeInt(ByteArrayOutputStream o, int v) {
        o.write(v < 0 ? 1 : 0);
        int a = Math.abs(v);
        for (int i = 0; i < 4; i++) {
            o.write((a >> (8 * i)) & 0xff);
        }
    }

    private static void writeString(ByteArrayOutputStream o, String s) {
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        writeInt(o, b.length);
        o.writeBytes(b);
    }

    @Test
    void readsCustomFormatVersions(@TempDir Path dir) throws Exception {
        Path f =
                Files.write(
                        dir.resolve("a.dump"),
                        customHeader("17.0 (Debian 17.0-1.pgdg120+1)", "17.0"));
        DumpInfo info = DumpHeaderReader.read(f);
        assertThat(info.format()).isEqualTo(Format.CUSTOM);
        assertThat(info.sourceMajor()).isEqualTo(17);
        assertThat(info.sourceVersion()).startsWith("17.0");
        assertThat(info.pgDumpVersion()).isEqualTo("17.0");
    }

    @Test
    void readsPlainSqlComments(@TempDir Path dir) throws Exception {
        Path f =
                Files.writeString(
                        dir.resolve("a.sql"),
                        """
                        --
                        -- PostgreSQL database dump
                        --

                        -- Dumped from database version 15.8
                        -- Dumped by pg_dump version 16.4

                        SET statement_timeout = 0;
                        """);
        DumpInfo info = DumpHeaderReader.read(f);
        assertThat(info.format()).isEqualTo(Format.PLAIN);
        assertThat(info.sourceMajor()).isEqualTo(15);
        assertThat(info.pgDumpVersion()).isEqualTo("16.4");
    }

    @Test
    void recognisesGzipAndGarbage(@TempDir Path dir) throws Exception {
        Path gz = Files.write(dir.resolve("a.gz"), new byte[] {0x1f, (byte) 0x8b, 8, 0, 0});
        assertThat(DumpHeaderReader.read(gz).format()).isEqualTo(Format.GZIP);
        Path bin = Files.write(dir.resolve("b.bin"), new byte[] {1, 2, 0, 4, 5});
        assertThat(DumpHeaderReader.read(bin).format()).isEqualTo(Format.UNKNOWN);
    }

    @Test
    void truncatedCustomHeaderDoesNotThrow(@TempDir Path dir) throws Exception {
        byte[] full = customHeader("16.4", "16.4");
        Path f = Files.write(dir.resolve("t.dump"), java.util.Arrays.copyOf(full, 14));
        DumpInfo info = DumpHeaderReader.read(f);
        assertThat(info.format()).isEqualTo(Format.CUSTOM);
        assertThat(info.sourceMajor()).isNull();
    }
}
