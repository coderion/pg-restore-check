package pl.coderion.pgrestorecheck.restore;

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

    @Test
    void doesNotJudgeSqlFromOtherTools() throws Exception {
        assertThat(plain("create table a (id int);\n")).isNull();
    }

    @Test
    void aTarArchiveNeedsItsEndMarker() throws Exception {
        byte[] archive = new byte[5 * 512];
        Arrays.fill(archive, 0, 3 * 512, (byte) 'x');
        assertThat(tar(archive)).isNull();
        assertThat(tar(Arrays.copyOf(archive, 3 * 512))).contains("cut off");
        assertThat(tar(Arrays.copyOf(archive, 2 * 512 + 100))).contains("cut off");
    }

    @Test
    void leavesOtherFormatsToPgRestore() throws Exception {
        Path file = Files.writeString(dir.resolve("a.dump"), "PGDMP");
        assertThat(DumpCompleteness.findTruncation(file, Format.CUSTOM)).isNull();
    }
}
