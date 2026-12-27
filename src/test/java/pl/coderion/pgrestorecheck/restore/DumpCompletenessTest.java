package pl.coderion.pgrestorecheck.restore;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import pl.coderion.pgrestorecheck.restore.DumpInfo.Format;

import static org.assertj.core.api.Assertions.assertThat;

class DumpCompletenessTest {

    private static final String HEADER = "--\n-- PostgreSQL database dump\n--\n\n";
    private static final String DATA = "COPY public.a (id) FROM stdin;\n1\n2\n\\.\n\n";
    private static final String END = "--\n-- PostgreSQL database dump complete\n--\n\n";
    private static final String CLUSTER_HEADER = "--\n-- PostgreSQL database cluster dump\n--\n\n";
    private static final String CLUSTER_END =
            "--\n-- PostgreSQL database cluster dump complete\n--\n\n";

    @TempDir Path dir;

    private String plain(String sql) throws Exception {
        Path file = Files.writeString(dir.resolve("a.sql"), sql);
        return DumpCompleteness.findTruncation(file, Format.PLAIN);
    }

    private String tar(byte[] bytes) throws Exception {
        Path file = Files.write(dir.resolve("a.tar"), bytes);
        return DumpCompleteness.findTruncation(file, Format.TAR);
    }

    @Test
    void acceptsCompletePlainDumps() throws Exception {
        assertThat(plain(HEADER + DATA + END)).isNull();
        // newer pg_dump versions write a psql command after the last comment
        assertThat(plain(HEADER + DATA + END + "\\unrestrict abc\n\n")).isNull();
        assertThat(plain((HEADER + DATA + END).replace("\n", "\r\n"))).isNull();
        assertThat(plain(HEADER + "-- filler\n".repeat(50_000) + END)).isNull();
    }

    @Test
    void rejectsPlainDumpsThatWereCutOff() throws Exception {
        assertThat(plain(HEADER + DATA)).contains("dump complete").contains("cut off");
        assertThat(plain(HEADER + DATA.substring(0, 35))).contains("cut off");
        assertThat(plain(HEADER + "-- filler\n".repeat(50_000))).contains("cut off");
        assertThat(plain(HEADER + DATA + END + HEADER + DATA)).contains("cut off");
    }

    @Test
    void aClusterDumpNeedsItsOwnEnd() throws Exception {
        String databases = CLUSTER_HEADER + HEADER + DATA + END;
        assertThat(plain(databases + CLUSTER_END)).isNull();
        assertThat(plain(databases)).contains("cluster dump complete");
    }

    /** {@code pg_dumpall --globals-only > f; pg_dump db >> f} */
    @Test
    void acceptsGlobalsFollowedByADatabase() throws Exception {
        String globals = CLUSTER_HEADER + "CREATE ROLE app;\n" + CLUSTER_END;
        assertThat(plain(globals + HEADER + DATA + END)).isNull();
        assertThat(plain(globals + HEADER + DATA)).contains("cut off");
        assertThat(plain(HEADER + DATA + END + globals)).isNull();
    }

    /** The markers have to be found wherever the chunks of a large file happen to begin. */
    @Test
    void findsTheEndOfTheGlobalsAtAnyChunkBoundary() throws Exception {
        String database = HEADER + "-- filler\n".repeat(10_000) + END;
        for (int distance = -600; distance <= 100; distance += 7) {
            int length = 1024 * 1024 + distance - CLUSTER_HEADER.length();
            String globals = CLUSTER_HEADER + "-".repeat(length) + "\n";
            assertThat(plain(globals + CLUSTER_END + database)).isNull();
            assertThat(plain(globals + database)).contains("cut off");
        }
    }

    @Test
    void doesNotJudgeSqlFromOtherTools() throws Exception {
        assertThat(plain("create table a (id int);\n")).isNull();
    }

    @Test
    void aTarArchiveNeedsItsEndMarker() throws Exception {
        byte[] archive = tarArchive("00000001750"); // 1000 bytes: two blocks
        assertThat(tar(archive)).isNull();
        assertThat(tar(Arrays.copyOf(archive, 4 * 512))).isNull(); // very old pg_dump
        assertThat(tar(Arrays.copyOf(archive, 3 * 512))).contains("cut off");
        assertThat(tar(Arrays.copyOf(archive, 2 * 512 + 100))).contains("cut off");
    }

    /** The member consists of zeros, so the last block alone looks like the end marker. */
    @Test
    void zerosInsideATarMemberAreNotTheEndMarker() throws Exception {
        assertThat(tar(tarArchive("00000100000"))).contains("cut off");
    }

    @Test
    void readsBinaryTarSizesAndReportsDamagedHeaders() throws Exception {
        byte[] huge = tarArchive("00000000000");
        huge[124] = (byte) 0x80;
        huge[131] = 9; // 9 * 2^32 bytes
        assertThat(tar(huge)).contains("cut off");
        byte[] damaged = tarArchive("00000001750");
        damaged[257] = 'x';
        assertThat(tar(damaged)).contains("damaged");
    }

    /** One member with content of zeros, two blocks long, and the end marker. */
    private static byte[] tarArchive(String octalSize) {
        byte[] archive = new byte[5 * 512];
        put(archive, 0, "toc.dat");
        put(archive, 124, octalSize);
        put(archive, 257, "ustar");
        return archive;
    }

    private static void put(byte[] target, int offset, String text) {
        byte[] bytes = text.getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(bytes, 0, target, offset, bytes.length);
    }

    @Test
    void leavesOtherFormatsToPgRestore() throws Exception {
        Path file = Files.writeString(dir.resolve("a.dump"), "PGDMP");
        assertThat(DumpCompleteness.findTruncation(file, Format.CUSTOM)).isNull();
    }
}
