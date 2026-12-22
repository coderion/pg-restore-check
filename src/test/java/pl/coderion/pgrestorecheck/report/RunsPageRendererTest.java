package pl.coderion.pgrestorecheck.report;

import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Test;

import pl.coderion.pgrestorecheck.report.ReportStore.Stored;

import static org.assertj.core.api.Assertions.assertThat;
import static pl.coderion.pgrestorecheck.report.ReportFixtures.report;

class RunsPageRendererTest {

    private static final Instant NOW = Instant.parse("2026-12-22T12:00:00Z");

    private static Stored stored(String id, RunReport r) {
        return new Stored(id, r);
    }

    @Test
    void listsRunsWithStatusAndLinks() {
        var ok = report("run00001", NOW.minusSeconds(7200), RunStatus.OK);
        var bad = report("run00002", NOW.minusSeconds(600), RunStatus.FAILED);
        String html =
                RunsPageRenderer.render(
                        List.of(
                                stored("report-20261222T115000Z-run00002", bad),
                                stored("report-20261222T100000Z-run00001", ok)),
                        NOW,
                        "/ui/runs/");

        assertThat(html)
                .contains("class=\"badge FAILED\"")
                .contains("class=\"badge OK\"")
                .contains("href=\"/ui/runs/report-20261222T115000Z-run00002\"")
                .contains("href=\"/ui/runs/report-20261222T100000Z-run00001\"")
                .contains("Restore failed: restored") // the reason of the failed run
                .contains("production ✗")
                .contains("production ✓")
                .contains("10 min 0 s ago")
                // the last success counts from the end of that run (45 s after it started)
                .contains("1 h 59 min ago");
        // the latest run is the failed one; the last success is the older run
        assertThat(html.indexOf("Latest run")).isLessThan(html.indexOf("Last success"));
    }

    @Test
    void isAPlainPageWithoutScriptsOrExternalResources() {
        String html = RunsPageRenderer.render(List.of(), NOW, "/ui/runs/");

        assertThat(html)
                .contains("No runs yet")
                .contains("default-src 'none'")
                .doesNotContain("<script")
                .doesNotContain("http://")
                .doesNotContain("https://");
    }

    @Test
    void escapesEverythingThatComesFromTheRun() {
        var evil =
                report(
                        "run00003",
                        NOW.minusSeconds(60),
                        RunStatus.FAILED,
                        "<script>alert(1)</script>.dump",
                        "boom");
        String html =
                RunsPageRenderer.render(
                        List.of(stored("report-20261222T115900Z-run00003", evil)),
                        NOW,
                        "/ui/runs/");

        assertThat(html)
                .doesNotContain("<script>alert(1)</script>")
                .contains("&lt;script&gt;alert(1)&lt;/script&gt;.dump");
    }

    @Test
    void theDetailPageLinksBackToTheList() {
        var r = report("run00004", NOW, RunStatus.OK);

        assertThat(HtmlReportRenderer.render(r, "/ui"))
                .contains("href=\"/ui\"")
                .contains("All runs");
        assertThat(HtmlReportRenderer.render(r)).doesNotContain("All runs");
    }
}
