package pl.coderion.pgrestorecheck.web;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;

import com.github.dockerjava.api.DockerClient;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import pl.coderion.pgrestorecheck.PgRestoreCheckApplication;
import pl.coderion.pgrestorecheck.report.ReportStore;
import pl.coderion.pgrestorecheck.report.ReportWriter;
import pl.coderion.pgrestorecheck.report.RunStatus;

import static org.assertj.core.api.Assertions.assertThat;
import static pl.coderion.pgrestorecheck.report.ReportFixtures.report;

/**
 * Boots the real application in {@code scheduled} mode with the web UI and basic authentication
 * switched on, over reports that were written by the real {@link ReportWriter}. The schedule is
 * yearly and nothing runs at startup, so no Docker is needed.
 */
@SpringBootTest(
        classes = PgRestoreCheckApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "pg-restore-check.mode=scheduled",
            "pg-restore-check.schedule=0 0 0 1 1 *",
            "pg-restore-check.source.type=local",
            "pg-restore-check.targets[0].name=pg16",
            "pg-restore-check.targets[0].image=postgres:16.4",
            "pg-restore-check.checks[0].foreign-keys=true",
            "pg-restore-check.web.enabled=true",
            "pg-restore-check.web.recent-runs=5",
            "pg-restore-check.web.auth.enabled=true",
            "pg-restore-check.web.auth.username=admin",
            "pg-restore-check.web.auth.password-from-env=UI_TEST_PASSWORD",
            // stands in for an environment variable: the application reads it through the
            // Environment
            "UI_TEST_PASSWORD=correct-horse-battery-staple"
        })
class WebUiTest {

    private static final Path WORK_DIR = createWorkDir();
    private static final Instant T0 = Instant.parse("2026-12-20T03:00:00Z");
    private static final String PASSWORD = "correct-horse-battery-staple";

    @DynamicPropertySource
    static void directories(DynamicPropertyRegistry registry) {
        registry.add("pg-restore-check.source.path", WORK_DIR::toString);
        registry.add("pg-restore-check.report-dir", () -> WORK_DIR.resolve("reports").toString());
    }

    @MockitoBean DockerClient dockerClient;

    @Value("${local.server.port}")
    int port;

    private static String okId;
    private static String failedId;

    @BeforeAll
    static void writeReports() {
        var writer = new ReportWriter(WORK_DIR.resolve("reports"));
        writer.write(report("okrun001", T0, RunStatus.OK));
        writer.write(
                report(
                        "badrun02",
                        T0.plusSeconds(86400),
                        RunStatus.FAILED,
                        "db-2026-12-21.dump",
                        "<b>bad</b> restore"));
        var recent = new ReportStore(WORK_DIR.resolve("reports")).recent(5);
        failedId = recent.get(0).id();
        okId = recent.get(1).id();
    }

    private HttpResponse<String> get(String path, String user, String password) throws Exception {
        var request =
                HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                        .timeout(Duration.ofSeconds(90))
                        .GET();
        if (user != null) {
            String token =
                    Base64.getEncoder()
                            .encodeToString(
                                    (user + ":" + password).getBytes(StandardCharsets.UTF_8));
            request.header("Authorization", "Basic " + token);
        }
        return HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NEVER)
                .build()
                .send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> get(String path) throws Exception {
        return get(path, "admin", PASSWORD);
    }

    @Test
    void everythingRequiresTheConfiguredCredentials() throws Exception {
        for (String path :
                new String[] {"/", "/ui", "/ui/runs/" + okId, "/api/runs", "/api/runs/" + okId}) {
            var none = get(path, null, null);
            assertThat(none.statusCode()).describedAs(path).isEqualTo(401);
            assertThat(none.headers().firstValue("WWW-Authenticate"))
                    .hasValueSatisfying(v -> assertThat(v).startsWith("Basic"));
            assertThat(get(path, "admin", "wrong").statusCode()).describedAs(path).isEqualTo(401);
            assertThat(get(path, "root", PASSWORD).statusCode()).describedAs(path).isEqualTo(401);
        }
    }

    @Test
    void theListShowsTheRunsNewestFirst() throws Exception {
        var response = get("/ui");

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.headers().firstValue("Content-Type"))
                .hasValueSatisfying(v -> assertThat(v).startsWith("text/html"));
        assertThat(response.headers().firstValue("Cache-Control"))
                .hasValueSatisfying(v -> assertThat(v).contains("no-store"));
        assertThat(response.headers().firstValue("X-Content-Type-Options")).hasValue("nosniff");
        String body = response.body();
        assertThat(body)
                .contains("/ui/runs/" + failedId)
                .contains("/ui/runs/" + okId)
                .contains("db-2026-12-21.dump");
        assertThat(body.indexOf(failedId)).isLessThan(body.indexOf(okId));
    }

    @Test
    void aRunPageIsRenderedFromTheStoredReportAndEscaped() throws Exception {
        var response = get("/ui/runs/" + failedId);

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body())
                .contains("Problems")
                .contains("&lt;b&gt;bad&lt;/b&gt; restore")
                .doesNotContain("<b>bad</b>")
                .contains("href=\"/ui\"")
                .contains("href=\"/api/runs/" + failedId + "\"");
    }

    @Test
    void unknownAndMalformedIdsAreNotFound() throws Exception {
        assertThat(get("/ui/runs/report-20260101T000000Z-unknown").statusCode()).isEqualTo(404);
        assertThat(get("/api/runs/report-20260101T000000Z-unknown").statusCode()).isEqualTo(404);
        for (String bad :
                new String[] {"latest", "history", "..%2F..%2Fapplication", "%2e%2e%2fsecret"}) {
            int status = get("/ui/runs/" + bad).statusCode();
            assertThat(status).describedAs(bad).isIn(400, 404);
            int apiStatus = get("/api/runs/" + bad).statusCode();
            assertThat(apiStatus).describedAs(bad).isIn(400, 404);
        }
    }

    @Test
    void theJsonApiListsRunsAndServesTheStoredReport() throws Exception {
        var list = get("/api/runs?limit=1");
        assertThat(list.statusCode()).isEqualTo(200);
        assertThat(list.headers().firstValue("Content-Type"))
                .hasValueSatisfying(v -> assertThat(v).startsWith("application/json"));
        assertThat(list.body())
                .contains("\"id\"")
                .contains(failedId)
                .contains("\"status\":\"FAILED\"")
                .doesNotContain(okId);

        var one = get("/api/runs/" + okId);
        assertThat(one.statusCode()).isEqualTo(200);
        assertThat(one.body()).contains("\"runId\" : \"okrun001\"").contains("\"status\" : \"OK\"");
    }

    @Test
    void theLimitIsCappedByTheConfiguredNumberOfRuns() throws Exception {
        assertThat(get("/api/runs?limit=100000").statusCode()).isEqualTo(200);
        assertThat(get("/api/runs?limit=0").statusCode()).isEqualTo(200);
    }

    @Test
    void theRootRedirectsToTheList() throws Exception {
        var response = get("/");

        assertThat(response.statusCode()).isEqualTo(302);
        assertThat(response.headers().firstValue("Location")).hasValue("/ui");
    }

    @Test
    void theActuatorEndpointsAreNotBehindTheUiPassword() throws Exception {
        assertThat(get("/actuator/health", null, null).statusCode()).isEqualTo(200);
    }

    private static Path createWorkDir() {
        try {
            return Files.createTempDirectory("pgrc-webui-test");
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
