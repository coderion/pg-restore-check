package pl.coderion.pgrestorecheck.app;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;

import com.github.dockerjava.api.DockerClient;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import pl.coderion.pgrestorecheck.PgRestoreCheckApplication;
import pl.coderion.pgrestorecheck.report.RunReport;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Boots the real application context in {@code scheduled} mode (no Docker needed: the service is
 * replaced by a counting stub that always fails, and the Docker client is mocked) and checks what
 * only this mode does: it runs once at startup, it keeps firing on the cron schedule even when
 * every run blows up, and it serves Prometheus metrics and health.
 */
@SpringBootTest(
        classes = PgRestoreCheckApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "pg-restore-check.mode=scheduled",
            // every second, so the test does not have to wait for a real schedule
            "pg-restore-check.schedule=* * * * * *",
            "pg-restore-check.run-on-startup=true",
            "pg-restore-check.source.type=local",
            "pg-restore-check.targets[0].name=pg16",
            "pg-restore-check.targets[0].image=postgres:16.4",
            "pg-restore-check.checks[0].foreign-keys=true"
        })
@Import(ScheduledModeTest.FailingServiceConfig.class)
class ScheduledModeTest {

    private static final Path WORK_DIR = createWorkDir();
    private static final AtomicInteger RUNS = new AtomicInteger();

    @DynamicPropertySource
    static void directories(DynamicPropertyRegistry registry) {
        registry.add("pg-restore-check.source.path", WORK_DIR::toString);
        registry.add("pg-restore-check.report-dir", () -> WORK_DIR.resolve("reports").toString());
    }

    @MockitoBean DockerClient dockerClient;

    @Value("${local.server.port}")
    int port;

    @Test
    void runsAtStartupAndKeepsFiringOnTheScheduleEvenWhenEveryRunFails() throws Exception {
        // startup run + at least 2 cron ticks, although every single run throws
        long deadline = System.nanoTime() + Duration.ofSeconds(20).toNanos();
        while (RUNS.get() < 3 && System.nanoTime() < deadline) {
            Thread.sleep(100);
        }
        assertThat(RUNS.get()).isGreaterThanOrEqualTo(3);
    }

    @Test
    void servesPrometheusMetrics() throws Exception {
        HttpResponse<String> response = get("/actuator/prometheus");

        assertThat(response.statusCode()).isEqualTo(200);
        // -1 means "no run has completed yet" (the service is a stub, nothing records a result)
        assertThat(response.body()).contains("pg_restore_check_last_status -1.0");
    }

    @Test
    void healthEndpointIsUp() throws Exception {
        HttpResponse<String> response = get("/actuator/health");

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).contains("\"UP\"");
    }

    // the very first scrape can take well over 10 s on a cold JVM, hence the generous timeout
    private HttpResponse<String> get(String path) throws IOException, InterruptedException {
        return HttpClient.newHttpClient()
                .send(
                        HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                                .timeout(Duration.ofSeconds(90))
                                .build(),
                        HttpResponse.BodyHandlers.ofString());
    }

    private static Path createWorkDir() {
        try {
            Path dir = Files.createTempDirectory("pg-restore-check-scheduled-");
            dir.toFile().deleteOnExit();
            return dir;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Stands in for the real service: counts runs and always throws. */
    @TestConfiguration(proxyBeanMethods = false)
    static class FailingServiceConfig {

        @Bean
        @Primary
        RestoreCheckService failingRestoreCheckService() {
            return new RestoreCheckService(null, null, null, null, null, null, null, null, null) {
                @Override
                public RunReport run() {
                    RUNS.incrementAndGet();
                    throw new IllegalStateException("boom");
                }
            };
        }
    }
}
