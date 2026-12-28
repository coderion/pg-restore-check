package pl.coderion.pgrestorecheck.notify;

import java.util.Map;
import java.util.function.Function;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import pl.coderion.pgrestorecheck.report.RunReport;

/**
 * Posts a short text message to a Slack incoming webhook (URL taken from an environment variable).
 */
public class SlackNotifier implements Notifier {

    private static final Logger log = LoggerFactory.getLogger(SlackNotifier.class);
    private static final ObjectMapper MAPPER = JsonMapper.builder().build();

    private final String envName;
    private final Function<String, String> env;
    private final WebhookPost post = new WebhookPost();

    public SlackNotifier(String envName) {
        this(envName, System::getenv);
    }

    public SlackNotifier(String envName, Function<String, String> env) {
        this.envName = envName;
        this.env = env;
    }

    @Override
    public String name() {
        return "slack";
    }

    @Override
    public void notify(RunReport report) throws Exception {
        String url = env.apply(envName);
        if (url == null || url.isBlank()) {
            log.warn("Slack notification skipped: environment variable {} is not set", envName);
            return;
        }
        url = url.strip();
        String body = MAPPER.writeValueAsString(Map.of("text", escape(RunSummary.text(report))));
        post.send("Slack", url, null, body);
    }

    /** Slack reads these three as markup, for example {@code <!channel>} would ping everyone. */
    static String escape(String text) {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
