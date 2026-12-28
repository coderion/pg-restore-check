package pl.coderion.pgrestorecheck.app;

import java.util.List;

import com.github.dockerjava.api.DockerClient;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import pl.coderion.pgrestorecheck.PgRestoreCheckApplication;
import pl.coderion.pgrestorecheck.notify.Notifier;

import static org.assertj.core.api.Assertions.assertThat;

/** Which channels the real application context creates from the configuration. */
class NotifierWiringTest {

    private static final String SOURCE = "pg-restore-check.source.path=.";

    @Nested
    @SpringBootTest(
            classes = PgRestoreCheckApplication.class,
            properties = {
                "pg-restore-check.mode=none",
                "pg-restore-check.source.type=local",
                SOURCE,
                "pg-restore-check.targets[0].image=postgres:16",
                "pg-restore-check.notify.google-chat-webhook-env=GCHAT",
                "pg-restore-check.notify.slack-webhook-env=SLACK",
                "pg-restore-check.notify.webhook.url-env=HOOK",
                "pg-restore-check.notify.email.host=smtp.example.com",
                "pg-restore-check.notify.email.from=check@example.com",
                "pg-restore-check.notify.email.to=ops@example.com"
            })
    class AllConfigured {

        @MockitoBean DockerClient dockerClient;

        @Autowired List<Notifier> notifiers;

        @Test
        void everyChannelIsActive() {
            assertThat(notifiers)
                    .extracting(Notifier::name)
                    .containsExactlyInAnyOrder("google-chat", "slack", "webhook", "email");
        }
    }

    @Nested
    @SpringBootTest(
            classes = PgRestoreCheckApplication.class,
            properties = {
                "pg-restore-check.mode=none",
                "pg-restore-check.source.type=local",
                SOURCE,
                "pg-restore-check.targets[0].image=postgres:16"
            })
    class NothingConfigured {

        @MockitoBean DockerClient dockerClient;

        @Autowired(required = false)
        List<Notifier> notifiers = List.of();

        @Test
        void noChannelIsActive() {
            assertThat(notifiers).isEmpty();
        }
    }
}
