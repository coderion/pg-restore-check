package pl.coderion.pgrestorecheck.notify;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import java.util.function.Function;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import pl.coderion.pgrestorecheck.report.RunReport;
import pl.coderion.pgrestorecheck.report.RunReport.TargetReport;

/**
 * Posts a short text message to a Google Chat incoming webhook (URL taken from an environment
 * variable).
 */
public class GoogleChatNotifier implements Notifier {

    private static final Logger log = LoggerFactory.getLogger(GoogleChatNotifier.class);
    private static final ObjectMapper MAPPER = JsonMapper.builder().build();

    private final String envName;
    private final Function<String, String> env;
    private final HttpClient client =
            HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

    public GoogleChatNotifier(String envName) {
        this(envName, System::getenv);
    }

    public GoogleChatNotifier(String envName, Function<String, String> env) {
        this.envName = envName;
        this.env = env;
    }

    @Override
    public String name() {
        return "google-chat";
    }

    @Override
    public void notify(RunReport report) throws Exception {
        String url = env.apply(envName);
        if (url == null || url.isBlank()) {
            log.warn(
                    "Google Chat notification skipped: environment variable {} is not set",
                    envName);
            return;
        }
        String body = MAPPER.writeValueAsString(Map.of("text", format(report)));
        HttpRequest request =
                HttpRequest.newBuilder(URI.create(url))
                        .timeout(Duration.ofSeconds(15))
                        .header("Content-Type", "application/json; charset=UTF-8")
                        .POST(HttpRequest.BodyPublishers.ofString(body))
                        .build();
        HttpResponse<Void> resp = client.send(request, HttpResponse.BodyHandlers.discarding());
        if (resp.statusCode() / 100 != 2) {
            // never print the URL: it contains the webhook key and token
            log.error("Google Chat webhook answered HTTP {}", resp.statusCode());
        }
    }

    static String format(RunReport r) {
        StringBuilder sb = new StringBuilder();
        sb.append("*pg-restore-check: ").append(r.status()).append("*\n");
        if (r.source() != null && r.source().file() != null) {
            sb.append("Backup: ").append(r.source().file());
            if (r.source().ageSeconds() != null) {
                sb.append(" (age ")
                        .append(Duration.ofSeconds(r.source().ageSeconds()).toHours())
                        .append(" h)");
            }
            sb.append('\n');
        }
        r.problems().forEach(p -> sb.append("- ").append(p).append('\n'));
        for (TargetReport t : r.targets()) {
            sb.append(t.ok() ? "OK " : "FAILED ")
                    .append(t.name())
                    .append(" (")
                    .append(t.image())
                    .append(')');
            if (t.restoreMs() != null) {
                sb.append(", restore ").append(t.restoreMs() / 1000).append(" s");
            }
            sb.append('\n');
            if (!t.ok() && t.message() != null) {
                sb.append("  ").append(t.message()).append('\n');
            }
            t.warnings().forEach(w -> sb.append("  warning: ").append(w).append('\n'));
            t.checks().stream()
                    .filter(c -> c.status().name().equals("FAILED"))
                    .forEach(c ->
                            sb.append("  check ")
                                    .append(c.name())
                                    .append(": ")
                                    .append(c.message())
                                    .append('\n'));
        }
        sb.append("Run ").append(r.runId());
        return sb.toString();
    }
}
