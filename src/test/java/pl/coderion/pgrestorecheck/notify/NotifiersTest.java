package pl.coderion.pgrestorecheck.notify;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import com.github.tomakehurst.wiremock.WireMockServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import pl.coderion.pgrestorecheck.config.RestoreCheckProperties.Email;
import pl.coderion.pgrestorecheck.config.RestoreCheckProperties.MailSecurity;
import pl.coderion.pgrestorecheck.report.RunReport;
import pl.coderion.pgrestorecheck.report.RunStatus;

import static com.github.tomakehurst.wiremock.client.WireMock.absent;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.matchingJsonPath;
import static com.github.tomakehurst.wiremock.client.WireMock.ok;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.serverError;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class NotifiersTest {

    private final WireMockServer http = new WireMockServer(options().dynamicPort());

    @BeforeEach
    void start() {
        http.start();
        http.stubFor(post(urlEqualTo("/hook")).willReturn(ok()));
    }

    @AfterEach
    void stop() {
        http.stop();
    }

    private static RunReport report(RunStatus status) {
        Instant now = Instant.parse("2026-12-27T03:00:00Z");
        return new RunReport(
                "run-1",
                now,
                now,
                0,
                status,
                List.of("<!channel> backup missing"),
                null,
                List.of());
    }

    private Function<String, String> env(Map<String, String> extra) {
        return name -> name.equals("URL") ? http.baseUrl() + "/hook" : extra.get(name);
    }

    @Test
    void slackGetsTheEscapedSummary() throws Exception {
        new SlackNotifier("URL", env(Map.of())).notify(report(RunStatus.FAILED));

        http.verify(
                postRequestedFor(urlEqualTo("/hook"))
                        .withRequestBody(
                                matchingJsonPath(
                                        "$.text",
                                        equalTo(
                                                "*pg-restore-check: FAILED*\n"
                                                        + "- &lt;!channel&gt; backup missing\n"
                                                        + "Run run-1"))));
    }

    @Test
    void theWebhookGetsTheReportWithTheAuthorizationHeader() throws Exception {
        new WebhookNotifier("URL", "AUTH", env(Map.of("AUTH", "Bearer test-token")))
                .notify(report(RunStatus.FAILED));

        http.verify(
                postRequestedFor(urlEqualTo("/hook"))
                        .withHeader("Authorization", equalTo("Bearer test-token"))
                        .withRequestBody(matchingJsonPath("$.runId", equalTo("run-1")))
                        .withRequestBody(matchingJsonPath("$.status", equalTo("FAILED")))
                        .withRequestBody(
                                matchingJsonPath("$.startedAt", equalTo("2026-12-27T03:00:00Z"))));
    }

    @Test
    void theAuthorizationHeaderIsOptional() throws Exception {
        new WebhookNotifier("URL", null, env(Map.of())).notify(report(RunStatus.FAILED));

        http.verify(postRequestedFor(urlEqualTo("/hook")).withHeader("Authorization", absent()));
    }

    @Test
    void nothingIsSentWhenAVariableIsNotSet() throws Exception {
        new SlackNotifier("MISSING", env(Map.of())).notify(report(RunStatus.FAILED));
        new WebhookNotifier("MISSING", null, env(Map.of())).notify(report(RunStatus.FAILED));
        // without its token the request would only be rejected, or worse, accepted anonymously
        new WebhookNotifier("URL", "AUTH", env(Map.of())).notify(report(RunStatus.FAILED));

        assertThat(http.getAllServeEvents()).isEmpty();
    }

    @Test
    void anErrorAnswerDoesNotFailTheRun() {
        http.stubFor(post(urlEqualTo("/hook")).willReturn(serverError()));

        assertThatCode(() ->
                        new WebhookNotifier("URL", null, env(Map.of()))
                                .notify(report(RunStatus.FAILED)))
                .doesNotThrowAnyException();
    }

    private static Email email(int port, MailSecurity security, String username) {
        return new Email(
                "127.0.0.1",
                port,
                security,
                username,
                username == null ? null : "SMTP_PASSWORD",
                "check@example.com",
                List.of("ops@example.com", "dba@example.com"));
    }

    @Test
    void theEmailReachesEveryRecipient() throws Exception {
        try (var smtp = new FakeSmtpServer(false)) {
            new EmailNotifier(email(smtp.port(), MailSecurity.NONE, null), name -> null)
                    .notify(report(RunStatus.FAILED));

            assertThat(smtp.recipients()).containsExactly("ops@example.com", "dba@example.com");
            assertThat(smtp.messages()).hasSize(1);
            assertThat(smtp.messages().get(0))
                    .contains("Subject: pg-restore-check: FAILED")
                    .contains("From: check@example.com")
                    .contains("backup missing")
                    .doesNotContain("*pg-restore-check");
        }
    }

    @Test
    void aRejectedRecipientIsAnError() throws Exception {
        try (var smtp = new FakeSmtpServer(true)) {
            var notifier =
                    new EmailNotifier(email(smtp.port(), MailSecurity.NONE, null), name -> null);

            assertThatThrownBy(() -> notifier.notify(report(RunStatus.FAILED)))
                    .isInstanceOf(org.springframework.mail.MailException.class);
            assertThat(smtp.messages()).isEmpty();
        }
    }

    @Test
    void starttlsDoesNotFallBackToPlainText() throws Exception {
        try (var smtp = new FakeSmtpServer(false)) {
            var notifier =
                    new EmailNotifier(
                            email(smtp.port(), MailSecurity.STARTTLS, null), name -> null);

            assertThatThrownBy(() -> notifier.notify(report(RunStatus.FAILED)))
                    .isInstanceOf(org.springframework.mail.MailException.class);
            assertThat(smtp.messages()).isEmpty();
        }
    }

    @Test
    void noEmailWithoutThePassword() throws Exception {
        try (var smtp = new FakeSmtpServer(false)) {
            new EmailNotifier(email(smtp.port(), MailSecurity.STARTTLS, "user"), name -> null)
                    .notify(report(RunStatus.FAILED));

            assertThat(smtp.messages()).isEmpty();
        }
    }

    @Test
    void oneFailingChannelDoesNotStopTheOthersAndSuccessIsQuiet() throws Exception {
        Notifier broken =
                new Notifier() {
                    @Override
                    public String name() {
                        return "broken";
                    }

                    @Override
                    public void notify(RunReport report) {
                        throw new IllegalStateException("down");
                    }
                };
        var dispatcher =
                new NotificationDispatcher(
                        List.of(broken, new SlackNotifier("URL", env(Map.of()))), false);

        dispatcher.dispatch(report(RunStatus.OK));
        assertThat(http.getAllServeEvents()).isEmpty();

        dispatcher.dispatch(report(RunStatus.FAILED));
        assertThat(http.getAllServeEvents()).hasSize(1);
    }
}
