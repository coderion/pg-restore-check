package pl.coderion.pgrestorecheck.config;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import pl.coderion.pgrestorecheck.TestConfig;

import static org.assertj.core.api.Assertions.assertThat;

class NotifyConfigValidationTest {

    private static List<String> problems(String... pairs) {
        Map<String, Object> config = new LinkedHashMap<>();
        config.put("pg-restore-check.source.type", "local");
        config.put("pg-restore-check.source.path", ".");
        config.put("pg-restore-check.targets[0].image", "postgres:16");
        for (int i = 0; i < pairs.length; i += 2) {
            config.put("pg-restore-check.notify." + pairs[i], pairs[i + 1]);
        }
        return ConfigValidator.findProblems(TestConfig.bind(config));
    }

    @Test
    void acceptsEveryChannelTogether() {
        assertThat(
                        problems(
                                "slack-webhook-env", "SLACK",
                                "webhook.url-env", "HOOK",
                                "webhook.authorization-env", "HOOK_AUTH",
                                "email.host", "smtp.example.com",
                                "email.username", "check@example.com",
                                "email.password-from-env", "SMTP_PASSWORD",
                                "email.from", "check@example.com",
                                "email.to", "ops@example.com,dba@example.com"))
                .isEmpty();
    }

    @Test
    void rejectsIncompleteChannels() {
        assertThat(problems("webhook.authorization-env", "HOOK_AUTH"))
                .anyMatch(p -> p.contains("webhook.url-env"));
        assertThat(problems("email.host", "smtp.example.com"))
                .anyMatch(p -> p.contains("host, from and at least one address"));
        assertThat(
                        problems(
                                "email.host", "smtp.example.com",
                                "email.from", "a@example.com",
                                "email.to", "b@example.com",
                                "email.username", "a@example.com"))
                .anyMatch(p -> p.contains("set together"));
    }

    @Test
    void rejectsAddressesThatCannotBeMailedTo() {
        assertThat(
                        problems(
                                "email.host", "smtp.example.com",
                                "email.from", "not an address",
                                "email.to", "ops@example.com,dba"))
                .anyMatch(p -> p.startsWith("notify.email.from"))
                .anyMatch(p -> p.startsWith("notify.email.to") && p.endsWith("dba"));
    }

    @Test
    void acceptsAnAddressWithADisplayName() {
        assertThat(
                        problems(
                                "email.host", "smtp.example.com",
                                "email.from", "Restore check <check@example.com>",
                                "email.to", "ops@example.com"))
                .isEmpty();
    }

    @Test
    void rejectsAPasswordOverAnUnencryptedConnection() {
        assertThat(
                        problems(
                                "email.host", "smtp.example.com",
                                "email.security", "none",
                                "email.from", "a@example.com",
                                "email.to", "b@example.com",
                                "email.username", "a@example.com",
                                "email.password-from-env", "SMTP_PASSWORD"))
                .anyMatch(p -> p.contains("unencrypted"));
    }
}
