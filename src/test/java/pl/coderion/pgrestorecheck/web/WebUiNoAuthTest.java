package pl.coderion.pgrestorecheck.web;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;

import com.github.dockerjava.api.DockerClient;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import pl.coderion.pgrestorecheck.PgRestoreCheckApplication;
import pl.coderion.pgrestorecheck.report.ReportWriter;
import pl.coderion.pgrestorecheck.report.RunStatus;

import static org.assertj.core.api.Assertions.assertThat;
import static pl.coderion.pgrestorecheck.report.ReportFixtures.report;

/** With the web UI on and {@code web.auth.enabled} left at its default, no login is asked for. */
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
            "pg-restore-check.web.enabled=true"
        })
class WebUiNoAuthTest {

    private static final Path WORK_DIR = createWorkDir();

    @DynamicPropertySource
    static void directories(DynamicPropertyRegistry registry) {
        registry.add("pg-restore-check.source.path", WORK_DIR::toString);
        registry.add("pg-restore-check.report-dir", () -> WORK_DIR.resolve("reports").toString());
    }

    @MockitoBean DockerClient dockerClient;

    @Value("${local.server.port}")
    int port;

    @BeforeAll
    static void writeReport() {
        new ReportWriter(WORK_DIR.resolve("reports"))
                .write(report("open0001", Instant.parse("2026-12-20T03:00:00Z"), RunStatus.OK));
    }

    private HttpResponse<String> get(String path) throws Exception {
        var request =
                HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                        .timeout(Duration.ofSeconds(90))
                        .GET()
                        .build();
        return HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void thePagesAreServedWithoutCredentials() throws Exception {
        var ui = get("/ui");
        assertThat(ui.statusCode()).isEqualTo(200);
        assertThat(ui.headers().firstValue("WWW-Authenticate")).isEmpty();
        assertThat(ui.body()).contains("open0001");
        assertThat(get("/api/runs").statusCode()).isEqualTo(200);
    }

    private static Path createWorkDir() {
        try {
            return Files.createTempDirectory("pgrc-webui-open-test");
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
