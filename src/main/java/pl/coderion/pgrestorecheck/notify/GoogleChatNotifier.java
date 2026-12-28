package pl.coderion.pgrestorecheck.notify;

import java.util.Map;
import java.util.function.Function;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import pl.coderion.pgrestorecheck.report.RunReport;

/**
 * Posts a short text message to a Google Chat incoming webhook (URL taken from an environment
 * variable).
 */
public class GoogleChatNotifier implements Notifier {

    private static final Logger log = LoggerFactory.getLogger(GoogleChatNotifier.class);
    private static final ObjectMapper MAPPER = JsonMapper.builder().build();

    private final String envName;
    private final Function<String, String> env;
    private final WebhookPost post = new WebhookPost();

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
        url = url.strip();
        String body =
                MAPPER.writeValueAsString(Map.of("text", withoutMentions(RunSummary.text(report))));
        post.send("Google Chat", url, null, body);
    }

    /**
     * Google Chat reads {@code <users/all>} as a mention of the whole space; a zero-width space
     * keeps the text readable and takes the meaning away.
     */
    static String withoutMentions(String text) {
        return text.replace("<", "<\u200B");
    }
}
