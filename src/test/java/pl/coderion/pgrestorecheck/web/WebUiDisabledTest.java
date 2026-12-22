package pl.coderion.pgrestorecheck.web;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;

import com.github.dockerjava.api.DockerClient;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import pl.coderion.pgrestorecheck.PgRestoreCheckApplication;

import static org.assertj.core.api.Assertions.assertThat;

/** The web UI is off unless {@code pg-restore-check.web.enabled=true}: its paths do not exist. */
@SpringBootTest(
        classes = PgRestoreCheckApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "pg-restore-check.mode=scheduled",
            "pg-restore-check.schedule=0 0 0 1 1 *",
            "pg-restore-check.source.type=local",
            "pg-restore-check.targets[0].name=pg16",
            "pg-restore-check.targets[0].image=postgres:16.4",
            "pg-restore-check.checks[0].foreign-keys=true"
        })
class WebUiDisabledTest {

    private static final Path WORK_DIR = createWorkDir();

    @DynamicPropertySource
    static void directories(DynamicPropertyRegistry registry) {
        registry.add("pg-restore-check.source.path", WORK_DIR::toString);
        registry.add("pg-restore-check.report-dir", () -> WORK_DIR.resolve("reports").toString());
    }

    @MockitoBean DockerClient dockerClient;

    @Value("${local.server.port}")
    int port;

    private int status(String path) throws Exception {
        var request =
                HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                        .timeout(Duration.ofSeconds(90))
                        .GET()
                        .build();
        return HttpClient.newHttpClient()
                .send(request, HttpResponse.BodyHandlers.discarding())
                .statusCode();
    }

    @Test
    void theUiAndTheApiDoNotExistByDefault() throws Exception {
        assertThat(status("/ui")).isEqualTo(404);
        assertThat(status("/api/runs")).isEqualTo(404);
        assertThat(status("/")).isEqualTo(404);
        assertThat(status("/actuator/health")).isEqualTo(200);
    }

    private static Path createWorkDir() {
        try {
            return Files.createTempDirectory("pgrc-webui-off-test");
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
