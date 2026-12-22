package pl.coderion.pgrestorecheck.report;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static pl.coderion.pgrestorecheck.report.ReportFixtures.report;

class ReportStoreTest {

    private static final Instant T0 = Instant.parse("2026-12-01T03:00:00Z");

    @TempDir Path dir;

    private void write(ReportWriter writer, int days, String runId, RunStatus status) {
        writer.write(report(runId, T0.plusSeconds(days * 86400L), status));
    }

    private List<String> jsonReports() throws Exception {
        try (var s = Files.list(dir)) {
            return s.map(p -> p.getFileName().toString())
                    .filter(n -> n.startsWith("report-") && n.endsWith(".json"))
                    .sorted()
                    .toList();
        }
    }

    @Test
    void readsBackWhatTheWriterWroteNewestFirst() {
        var writer = new ReportWriter(dir);
        write(writer, 0, "aaaa0001", RunStatus.OK);
        write(writer, 1, "aaaa0002", RunStatus.FAILED);
        write(writer, 2, "aaaa0003", RunStatus.OK);

        var runs = new ReportStore(dir).recent(10);

        assertThat(runs)
                .extracting(s -> s.report().runId())
                .containsExactly("aaaa0003", "aaaa0002", "aaaa0001");
        assertThat(runs.get(1).report().status()).isEqualTo(RunStatus.FAILED);
        assertThat(runs.get(1).report().problems()).hasSize(1);
        assertThat(runs.get(1).report().targets().get(0).checks()).hasSize(2);
        assertThat(runs.get(0).report().startedAt()).isEqualTo(T0.plusSeconds(2 * 86400L));
        assertThat(runs.get(0).id()).startsWith("report-").endsWith("-aaaa0003");
    }

    @Test
    void limitsTheNumberOfRuns() {
        var writer = new ReportWriter(dir);
        for (int i = 0; i < 5; i++) {
            write(writer, i, "bbbb000" + i, RunStatus.OK);
        }

        assertThat(new ReportStore(dir).recent(2))
                .extracting(s -> s.report().runId())
                .containsExactly("bbbb0004", "bbbb0003");
    }

    @Test
    void anEmptyOrMissingDirectoryIsNotAnError() {
        assertThat(new ReportStore(dir).recent(10)).isEmpty();
        assertThat(new ReportStore(dir.resolve("does-not-exist")).recent(10)).isEmpty();
    }

    @Test
    void findsOneReportByIdAndRefusesMalformedIds() throws Exception {
        write(new ReportWriter(dir), 0, "cccc0001", RunStatus.OK);
        var store = new ReportStore(dir);
        String id = store.recent(1).get(0).id();

        assertThat(store.find(id)).isPresent();
        assertThat(store.rawJson(id)).isPresent();
        assertThat(store.find("report-20260101T000000Z-nope")).isEmpty();
        // ids come from the URL: nothing that is not exactly a report id may reach the file system
        for (String bad :
                new String[] {
                    "../secret",
                    "..\\secret",
                    "report-../x",
                    "latest",
                    "history",
                    id + "/../x",
                    "",
                    id + ".json"
                }) {
            assertThat(store.find(bad)).describedAs(bad).isEmpty();
            assertThat(store.rawJson(bad)).describedAs(bad).isEmpty();
        }
    }

    @Test
    void anUnreadableFileIsSkippedWithoutHidingTheOthers() throws Exception {
        write(new ReportWriter(dir), 0, "dddd0001", RunStatus.OK);
        Files.writeString(dir.resolve("report-20261215T030000Z-broken01.json"), "{ not json");
        write(new ReportWriter(dir), 2, "dddd0002", RunStatus.OK);

        assertThat(new ReportStore(dir).recent(10))
                .extracting(s -> s.report().runId())
                .containsExactly("dddd0002", "dddd0001");
    }

    @Test
    void ignoresFieldsThatAreNotKnownYet() throws Exception {
        write(new ReportWriter(dir), 0, "eeee0001", RunStatus.OK);
        Path file = jsonReports().stream().map(dir::resolve).findFirst().orElseThrow();
        Files.writeString(
                file, Files.readString(file).replaceFirst("\\{", "{ \"addedInTheFuture\": 42,"));

        assertThat(new ReportStore(dir).recent(10)).hasSize(1);
    }

    @Test
    void retentionKeepsTheNewestAndRemovesBothFilesOfTheOldOnes() throws Exception {
        var writer = new ReportWriter(dir, 3);
        for (int i = 0; i < 6; i++) {
            write(writer, i, "ffff000" + i, RunStatus.OK);
        }

        assertThat(jsonReports()).hasSize(3).allMatch(n -> n.matches(".*-ffff000[345]\\.json"));
        try (var s = Files.list(dir)) {
            assertThat(s.map(p -> p.getFileName().toString()).filter(n -> n.endsWith(".html")))
                    .hasSize(4); // three reports + latest.html
        }
        // files that are not reports are never touched
        assertThat(dir.resolve("latest.json")).exists();
        assertThat(dir.resolve("latest.html")).exists();
    }

    @Test
    void retentionNeverTouchesHistoryOrForeignFiles() throws Exception {
        Files.writeString(dir.resolve("history.json"), "{}");
        Files.writeString(dir.resolve("notes.txt"), "keep me");
        Files.writeString(dir.resolve("report-old.json"), "not a report id");
        var writer = new ReportWriter(dir, 1);
        for (int i = 0; i < 3; i++) {
            write(writer, i, "gggg000" + i, RunStatus.OK);
        }

        assertThat(jsonReports()).contains("report-old.json").hasSize(2);
        assertThat(dir.resolve("history.json")).exists();
        assertThat(dir.resolve("notes.txt")).exists();
    }

    @Test
    void zeroKeepsEveryReport() throws Exception {
        var writer = new ReportWriter(dir, 0);
        for (int i = 0; i < 5; i++) {
            write(writer, i, "hhhh000" + i, RunStatus.OK);
        }

        assertThat(jsonReports()).hasSize(5);
        assertThat(ReportFiles.prune(dir, 0)).isZero();
    }
}
