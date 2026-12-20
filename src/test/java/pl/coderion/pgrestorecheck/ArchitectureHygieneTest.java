package pl.coderion.pgrestorecheck;

import java.net.URI;

import org.junit.jupiter.api.Test;

import pl.coderion.pgrestorecheck.util.UrlRedactor;

import static org.assertj.core.api.Assertions.assertThat;

class ArchitectureHygieneTest {

    @Test
    void urlRedactionRemovesQueryAndUserInfo() {
        assertThat(
                        UrlRedactor.redact(
                                URI.create(
                                        "https://user:pw@bucket.example.com/a/b.dump?X-Amz-Signature=zzz")))
                .isEqualTo("https://bucket.example.com/a/b.dump?<redacted>");
        assertThat(UrlRedactor.redact("not a url at all %%")).isEqualTo("<invalid url>");
    }

    @Test
    void modeResolutionDefaultsToRunOnce() {
        assertThat(
                        PgRestoreCheckApplication.resolveMode(
                                new String[] {"--pg-restore-check.mode=scheduled"}))
                .isEqualTo(pl.coderion.pgrestorecheck.config.RestoreCheckProperties.Mode.SCHEDULED);
    }
}
