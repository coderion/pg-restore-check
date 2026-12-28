package pl.coderion.pgrestorecheck.notify;

import java.util.Locale;
import java.util.function.Function;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import pl.coderion.pgrestorecheck.report.RunReport;

/** Posts the whole report, the same JSON as in the report directory, to any HTTP endpoint. */
public class WebhookNotifier implements Notifier {

    private static final Logger log = LoggerFactory.getLogger(WebhookNotifier.class);
    private static final ObjectMapper MAPPER = JsonMapper.builder().build();

    private final String urlEnv;
    private final String authorizationEnv;
    private final boolean allowInsecureHttp;
    private final Function<String, String> env;
    private final WebhookPost post = new WebhookPost();

    public WebhookNotifier(String urlEnv, String authorizationEnv, boolean allowInsecureHttp) {
        this(urlEnv, authorizationEnv, allowInsecureHttp, System::getenv);
    }

    /**
     * @param authorizationEnv variable with the value of the {@code Authorization} header, or
     *     {@code null} to send none
     * @param allowInsecureHttp send over plain {@code http://} as well
     */
    public WebhookNotifier(
            String urlEnv,
            String authorizationEnv,
            boolean allowInsecureHttp,
            Function<String, String> env) {
        this.urlEnv = urlEnv;
        this.authorizationEnv = authorizationEnv;
        this.allowInsecureHttp = allowInsecureHttp;
        this.env = env;
    }

    @Override
    public String name() {
        return "webhook";
    }

    @Override
    public void notify(RunReport report) throws Exception {
        String url = env.apply(urlEnv);
        if (url == null || url.isBlank()) {
            log.warn("Webhook notification skipped: environment variable {} is not set", urlEnv);
            return;
        }
        url = url.strip();
        if (!allowInsecureHttp && url.toLowerCase(Locale.ROOT).startsWith("http:")) {
            throw new NotificationException(
                    "the URL uses plain http, which would send the report and the token"
                            + " unencrypted; use https or set"
                            + " notify.webhook.allow-insecure-http: true");
        }
        String authorization = null;
        if (authorizationEnv != null && !authorizationEnv.isBlank()) {
            authorization = env.apply(authorizationEnv);
            if (authorization == null || authorization.isBlank()) {
                log.warn(
                        "Webhook notification skipped: environment variable {} is not set",
                        authorizationEnv);
                return;
            }
        }
        post.send(
                "Generic",
                url,
                authorization == null ? null : authorization.strip(),
                MAPPER.writeValueAsString(report));
    }
}
