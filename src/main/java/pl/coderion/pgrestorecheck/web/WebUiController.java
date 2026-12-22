package pl.coderion.pgrestorecheck.web;

import java.time.Clock;
import java.util.List;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import pl.coderion.pgrestorecheck.config.RestoreCheckProperties;
import pl.coderion.pgrestorecheck.report.HtmlReportRenderer;
import pl.coderion.pgrestorecheck.report.ReportStore;
import pl.coderion.pgrestorecheck.report.ReportStore.Stored;
import pl.coderion.pgrestorecheck.report.RunReport;
import pl.coderion.pgrestorecheck.report.RunsPageRenderer;

/**
 * The web UI: a list of recent runs, one page per run and the same data as JSON. Everything is read
 * from the report directory; nothing here writes. Enabled with {@code
 * pg-restore-check.web.enabled}.
 */
@RestController
@ConditionalOnProperty(prefix = "pg-restore-check.web", name = "enabled", havingValue = "true")
class WebUiController {

    private static final String DETAILS_PREFIX = "/ui/runs/";

    private final ReportStore store;
    private final int recentRuns;
    private final Clock clock;

    WebUiController(ReportStore store, RestoreCheckProperties props, Clock clock) {
        this.store = store;
        this.recentRuns = props.web().recentRuns();
        this.clock = clock;
    }

    @GetMapping("/")
    ResponseEntity<Void> root() {
        return ResponseEntity.status(HttpStatus.FOUND).header(HttpHeaders.LOCATION, "/ui").build();
    }

    @GetMapping(value = "/ui", produces = MediaType.TEXT_HTML_VALUE)
    ResponseEntity<String> runs() {
        String html =
                RunsPageRenderer.render(store.recent(recentRuns), clock.instant(), DETAILS_PREFIX);
        return page(html);
    }

    @GetMapping(value = "/ui/runs/{id}", produces = MediaType.TEXT_HTML_VALUE)
    ResponseEntity<String> run(@PathVariable String id) {
        return store.find(id)
                .map(Stored::report)
                .map(r -> page(HtmlReportRenderer.render(r, "/ui", "/api/runs/" + id)))
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    @GetMapping(value = "/api/runs", produces = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<String> apiRuns(@RequestParam(defaultValue = "20") int limit) {
        int n = Math.max(1, Math.min(limit, recentRuns));
        List<RunSummary> summaries = store.recent(n).stream().map(RunSummary::of).toList();
        return json(store.mapper().writeValueAsString(summaries));
    }

    @GetMapping(value = "/api/runs/{id}", produces = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<byte[]> apiRun(@PathVariable String id) {
        return store.rawJson(id)
                .map(bytes ->
                        ResponseEntity.ok()
                                .headers(WebUiController::secure)
                                .contentType(MediaType.APPLICATION_JSON)
                                .body(bytes))
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    /** One line of the JSON list; the full report is at {@code /api/runs/{id}}. */
    record RunSummary(
            String id,
            String runId,
            java.time.Instant startedAt,
            java.time.Instant finishedAt,
            long durationMs,
            String status,
            long failedChecks,
            String backupFile,
            Long backupAgeSeconds) {

        static RunSummary of(Stored s) {
            RunReport r = s.report();
            return new RunSummary(
                    s.id(),
                    r.runId(),
                    r.startedAt(),
                    r.finishedAt(),
                    r.durationMs(),
                    r.status().name(),
                    r.failedChecks(),
                    r.source() == null ? null : r.source().file(),
                    r.source() == null ? null : r.source().ageSeconds());
        }
    }

    private static ResponseEntity<String> page(String html) {
        return ResponseEntity.ok()
                .headers(WebUiController::secure)
                .contentType(new MediaType("text", "html", java.nio.charset.StandardCharsets.UTF_8))
                .body(html);
    }

    private static ResponseEntity<String> json(String body) {
        return ResponseEntity.ok()
                .headers(WebUiController::secure)
                .contentType(MediaType.APPLICATION_JSON)
                .body(body);
    }

    /** The pages show internal details: never cache them, never let a browser guess the type. */
    private static void secure(HttpHeaders h) {
        h.setCacheControl(CacheControl.noStore());
        h.set("X-Content-Type-Options", "nosniff");
        h.set("Referrer-Policy", "no-referrer");
        h.set("X-Frame-Options", "DENY");
    }
}
