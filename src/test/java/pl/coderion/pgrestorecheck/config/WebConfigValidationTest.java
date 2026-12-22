package pl.coderion.pgrestorecheck.config;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import pl.coderion.pgrestorecheck.TestConfig;

import static org.assertj.core.api.Assertions.assertThat;

class WebConfigValidationTest {

    @TempDir Path tmp;

    private List<String> problems(Map<String, Object> extra) {
        Map<String, Object> p = new HashMap<>();
        p.put("pg-restore-check.source.type", "local");
        p.put("pg-restore-check.source.path", tmp.toString());
        p.put("pg-restore-check.targets[0].image", "postgres:16");
        p.putAll(extra);
        return ConfigValidator.findProblems(TestConfig.bind(p));
    }

    @Test
    void theWebUiAndRetentionAreOffByDefault() {
        var props =
                TestConfig.bind(
                        Map.of(
                                "pg-restore-check.source.type",
                                "local",
                                "pg-restore-check.source.path",
                                tmp.toString()));

        assertThat(props.web().enabled()).isFalse();
        assertThat(props.keepReports()).isZero();
        assertThat(problems(Map.of())).isEmpty();
    }

    @Test
    void theWebUiNeedsScheduledMode() {
        assertThat(problems(Map.of("pg-restore-check.web.enabled", "true")))
                .anyMatch(s -> s.contains("web.enabled needs mode: scheduled"));
        assertThat(
                        problems(
                                Map.of(
                                        "pg-restore-check.web.enabled", "true",
                                        "pg-restore-check.mode", "scheduled",
                                        "pg-restore-check.schedule", "0 0 3 * * *")))
                .isEmpty();
    }

    private static final Map<String, Object> UI =
            Map.of(
                    "pg-restore-check.web.enabled", "true",
                    "pg-restore-check.mode", "scheduled",
                    "pg-restore-check.schedule", "0 0 3 * * *");

    private List<String> uiProblems(Map<String, Object> extra) {
        Map<String, Object> all = new HashMap<>(UI);
        all.putAll(extra);
        return problems(all);
    }

    @Test
    void authenticationIsOffUnlessSwitchedOn() {
        assertThat(uiProblems(Map.of())).isEmpty();
        assertThat(
                        TestConfig.bind(
                                        Map.of(
                                                "pg-restore-check.source.type",
                                                "local",
                                                "pg-restore-check.source.path",
                                                tmp.toString()))
                                .web()
                                .auth()
                                .enabled())
                .isFalse();
    }

    @Test
    void enabledAuthenticationNeedsUsernameAndPasswordVariable() {
        assertThat(uiProblems(Map.of("pg-restore-check.web.auth.enabled", "true")))
                .anyMatch(s -> s.contains("web.auth.enabled needs both web.auth.username"));
        assertThat(
                        uiProblems(
                                Map.of(
                                        "pg-restore-check.web.auth.enabled", "true",
                                        "pg-restore-check.web.auth.username", "admin")))
                .anyMatch(s -> s.contains("needs both"));
        assertThat(
                        uiProblems(
                                Map.of(
                                        "pg-restore-check.web.auth.enabled", "true",
                                        "pg-restore-check.web.auth.username", "admin",
                                        "pg-restore-check.web.auth.password-from-env",
                                                "UI_PASSWORD")))
                .isEmpty();
    }

    @Test
    void credentialsWithoutTheSwitchAreRejectedSoTheUiIsNotLeftOpenByMistake() {
        assertThat(
                        uiProblems(
                                Map.of(
                                        "pg-restore-check.web.auth.username", "admin",
                                        "pg-restore-check.web.auth.password-from-env",
                                                "UI_PASSWORD")))
                .anyMatch(s -> s.contains("web.auth.enabled is false"));
    }

    @Test
    void authenticationNeedsTheWebUi() {
        assertThat(
                        problems(
                                Map.of(
                                        "pg-restore-check.web.auth.enabled", "true",
                                        "pg-restore-check.web.auth.username", "admin",
                                        "pg-restore-check.web.auth.password-from-env",
                                                "UI_PASSWORD")))
                .anyMatch(s -> s.contains("web.auth.enabled needs web.enabled"));
    }

    @Test
    void rangesAreChecked() {
        assertThat(problems(Map.of("pg-restore-check.keep-reports", "-1")))
                .anyMatch(s -> s.contains("keep-reports must be >= 0"));
        assertThat(
                        problems(
                                Map.of(
                                        "pg-restore-check.web.enabled", "true",
                                        "pg-restore-check.mode", "scheduled",
                                        "pg-restore-check.schedule", "0 0 3 * * *",
                                        "pg-restore-check.web.recent-runs", "0")))
                .anyMatch(s -> s.contains("web.recent-runs"));
    }
}
