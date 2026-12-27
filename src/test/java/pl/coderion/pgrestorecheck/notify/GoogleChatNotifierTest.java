package pl.coderion.pgrestorecheck.notify;

import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Test;

import pl.coderion.pgrestorecheck.report.RunReport;
import pl.coderion.pgrestorecheck.report.RunReport.TargetReport;
import pl.coderion.pgrestorecheck.report.RunStatus;

import static org.assertj.core.api.Assertions.assertThat;

class GoogleChatNotifierTest {

    @Test
    void theMessageContainsWarningsOfASuccessfulRun() {
        var target =
                new TargetReport(
                        "production",
                        "postgres:16",
                        true,
                        "16.4",
                        3000L,
                        42_000L,
                        "restored and verified",
                        List.of("All restored tables are empty"),
                        List.of());
        Instant now = Instant.parse("2026-12-27T03:00:00Z");
        var report =
                new RunReport("run-1", now, now, 0, RunStatus.OK, List.of(), null, List.of(target));

        assertThat(GoogleChatNotifier.format(report))
                .contains("OK production")
                .contains("warning: All restored tables are empty");
    }
}
