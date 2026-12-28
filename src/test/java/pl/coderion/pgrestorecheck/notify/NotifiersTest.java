package pl.coderion.pgrestorecheck.notify;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;

import com.github.tomakehurst.wiremock.WireMockServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.mail.javamail.JavaMailSenderImpl;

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
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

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
        new WebhookNotifier("URL", "AUTH", true, env(Map.of("AUTH", "Bearer test-token\n")))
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
        new WebhookNotifier("URL", null, true, env(Map.of())).notify(report(RunStatus.FAILED));

        http.verify(postRequestedFor(urlEqualTo("/hook")).withHeader("Authorization", absent()));
    }

    @Test
    void nothingIsSentWhenAVariableIsNotSet() throws Exception {
        new SlackNotifier("MISSING", env(Map.of())).notify(report(RunStatus.FAILED));
        new WebhookNotifier("MISSING", null, true, env(Map.of())).notify(report(RunStatus.FAILED));
        // without its token the request would only be rejected, or worse, accepted anonymously
        new WebhookNotifier("URL", "AUTH", true, env(Map.of())).notify(report(RunStatus.FAILED));

        assertThat(http.getAllServeEvents()).isEmpty();
    }

    @Test
    void anErrorAnswerDoesNotFailTheRun() {
        http.stubFor(post(urlEqualTo("/hook")).willReturn(serverError()));

        assertThatCode(() ->
                        new WebhookNotifier("URL", null, true, env(Map.of()))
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
                    .isInstanceOf(NotificationException.class);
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
                    .isInstanceOf(NotificationException.class);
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

    @Test
    void plainHttpIsRefusedUnlessAllowed() {
        var notifier = new WebhookNotifier("URL", null, false, env(Map.of()));

        assertThatThrownBy(() -> notifier.notify(report(RunStatus.FAILED)))
                .isInstanceOf(NotificationException.class)
                .hasMessageContaining("allow-insecure-http")
                .hasMessageNotContaining("/hook");
        assertThat(http.getAllServeEvents()).isEmpty();
    }

    @Test
    void aBadUrlOrTokenIsExplainedWithoutShowingIt() {
        var badUrl =
                new WebhookNotifier(
                        "BAD", null, true, name -> "https://hooks.example.com/secret key");
        var badToken =
                new WebhookNotifier(
                        "URL", "AUTH", true, env(Map.of("AUTH", "Bearer secret\nsecond-line")));

        assertThatThrownBy(() -> badUrl.notify(report(RunStatus.FAILED)))
                .isInstanceOf(NotificationException.class)
                .hasMessageContaining("not a valid")
                .hasMessageNotContaining("secret");
        assertThatThrownBy(() -> badToken.notify(report(RunStatus.FAILED)))
                .isInstanceOf(NotificationException.class)
                .hasMessageContaining("Authorization")
                .hasMessageNotContaining("secret");
    }

    @Test
    void anAnswerThatNeverEndsIsGivenUp() throws Exception {
        try (var server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            var held = new CopyOnWriteArrayList<Socket>();
            Thread.ofVirtual()
                    .start(() -> {
                        try {
                            Socket socket = server.accept();
                            held.add(socket);
                            socket.getOutputStream()
                                    .write(
                                            "HTTP/1.1 200 OK\r\nContent-Length: 10\r\n\r\n"
                                                    .getBytes(StandardCharsets.US_ASCII));
                        } catch (IOException e) {
                            // the test is over
                        }
                    });
            var post = new WebhookPost(Duration.ofMillis(500));

            assertTimeoutPreemptively(
                    Duration.ofSeconds(10),
                    () ->
                            assertThatThrownBy(() ->
                                            post.send(
                                                    "Test",
                                                    "http://127.0.0.1:" + server.getLocalPort(),
                                                    null,
                                                    "{}"))
                                    .isInstanceOf(NotificationException.class)
                                    .hasMessageContaining("no complete answer"));
            for (Socket socket : held) {
                socket.close();
            }
        }
    }

    @Test
    void oneRefusedAddressDoesNotKeepTheMailFromTheOthers() throws Exception {
        try (var smtp = new FakeSmtpServer("ops@example.com"::equals, null)) {
            var notifier =
                    new EmailNotifier(email(smtp.port(), MailSecurity.NONE, null), name -> null);

            assertThatThrownBy(() -> notifier.notify(report(RunStatus.FAILED)))
                    .isInstanceOf(NotificationException.class)
                    .hasMessageContaining("550");
            assertThat(smtp.recipients()).containsExactly("dba@example.com");
            assertThat(smtp.messages()).hasSize(1);
        }
    }

    @Test
    void logsInWithThePasswordFromTheVariable() throws Exception {
        try (var smtp = new FakeSmtpServer(address -> false, "test password")) {
            new EmailNotifier(
                            email(smtp.port(), MailSecurity.NONE, "user"),
                            name -> "test password\r\n")
                    .notify(report(RunStatus.FAILED));

            assertThat(smtp.logins()).containsExactly("user:test password");
            assertThat(smtp.messages()).hasSize(1);
        }
    }

    @Test
    void aWrongPasswordIsExplainedWithoutShowingIt() throws Exception {
        try (var smtp = new FakeSmtpServer(address -> false, "right")) {
            var notifier =
                    new EmailNotifier(
                            email(smtp.port(), MailSecurity.NONE, "user"), name -> "wrong-secret");

            assertThatThrownBy(() -> notifier.notify(report(RunStatus.FAILED)))
                    .isInstanceOf(NotificationException.class)
                    .hasMessageContaining("535")
                    .hasMessageNotContaining("wrong-secret");
            assertThat(smtp.messages()).isEmpty();
        }
    }

    @Test
    void thePasswordIsRemovedFromAReason() {
        assertThat(EmailNotifier.reason(new IllegalStateException("bad\n s3cret"), "s3cret"))
                .isEqualTo("IllegalStateException: bad ***");
    }

    private static Properties mailProperties(MailSecurity security, Integer port) {
        var config =
                new Email(
                        "smtp.example.com",
                        port,
                        security,
                        null,
                        null,
                        "a@example.com",
                        List.of("b@example.com"));
        JavaMailSenderImpl sender = new EmailNotifier(config, name -> null).sender();
        Properties properties = sender.getJavaMailProperties();
        properties.setProperty("port", String.valueOf(sender.getPort()));
        return properties;
    }

    @Test
    void eachSecurityHasItsPortAndSettings() {
        assertThat(mailProperties(MailSecurity.STARTTLS, null))
                .containsEntry("port", "587")
                .containsEntry("mail.smtp.starttls.required", "true")
                .containsEntry("mail.smtp.ssl.checkserveridentity", "true")
                .doesNotContainKey("mail.smtp.ssl.enable");
        assertThat(mailProperties(MailSecurity.TLS, null))
                .containsEntry("port", "465")
                .containsEntry("mail.smtp.ssl.enable", "true")
                .containsEntry("mail.smtp.ssl.checkserveridentity", "true");
        assertThat(mailProperties(MailSecurity.NONE, null))
                .containsEntry("port", "25")
                .doesNotContainKeys("mail.smtp.ssl.enable", "mail.smtp.starttls.enable");
        assertThat(mailProperties(MailSecurity.TLS, 2465)).containsEntry("port", "2465");
    }

    @Test
    void tlsDoesNotTalkToAPlainServer() throws Exception {
        try (var smtp = new FakeSmtpServer(false)) {
            var notifier =
                    new EmailNotifier(email(smtp.port(), MailSecurity.TLS, null), name -> null);

            assertThatThrownBy(() -> notifier.notify(report(RunStatus.FAILED)))
                    .isInstanceOf(NotificationException.class);
            assertThat(smtp.messages()).isEmpty();
        }
    }

    @Test
    void googleChatTextCannotMentionAnybody() throws Exception {
        new GoogleChatNotifier("URL", env(Map.of())).notify(report(RunStatus.FAILED));

        assertThat(http.getAllServeEvents().get(0).getRequest().getBodyAsString())
                .contains("<\u200B!channel>")
                .doesNotContain("<!");
        assertThat(GoogleChatNotifier.withoutMentions("<users/all>"))
                .isEqualTo("<\u200Busers/all>");
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void theLogHasTheSafeReasonButNotOtherMessages(CapturedOutput output) {
        Notifier safe = failing("safe", new NotificationException("535 authentication failed"));
        Notifier other = failing("other", new IllegalStateException("https://secret.example.com"));

        new NotificationDispatcher(List.of(safe, other), false).dispatch(report(RunStatus.FAILED));

        assertThat(output)
                .contains("Notifier 'safe' failed: 535 authentication failed")
                .contains("Notifier 'other' failed: IllegalStateException")
                .doesNotContain("secret.example.com");
    }

    private static Notifier failing(String name, Exception failure) {
        return new Notifier() {
            @Override
            public String name() {
                return name;
            }

            @Override
            public void notify(RunReport report) throws Exception {
                throw failure;
            }
        };
    }
}
