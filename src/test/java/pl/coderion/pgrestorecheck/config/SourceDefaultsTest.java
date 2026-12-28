package pl.coderion.pgrestorecheck.config;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import pl.coderion.pgrestorecheck.TestConfig;
import pl.coderion.pgrestorecheck.config.RestoreCheckProperties.SourceType;

import static org.assertj.core.api.Assertions.assertThat;

class SourceDefaultsTest {

    @TempDir Path tmp;

    private static RestoreCheckProperties bind(String... pairs) {
        Map<String, Object> config = new LinkedHashMap<>();
        config.put("pg-restore-check.targets[0].image", "postgres:16");
        for (int i = 0; i < pairs.length; i += 2) {
            config.put("pg-restore-check.source." + pairs[i], pairs[i + 1]);
        }
        return TestConfig.bind(config);
    }

    @Test
    void onlyAnImageMeansLocalBackupsInSlashBackups() {
        var source = bind().source();

        assertThat(source.type()).isEqualTo(SourceType.LOCAL);
        assertThat(source.path()).isEqualTo(Path.of("/backups"));
        assertThat(source.pattern()).isEqualTo("*");
    }

    @Test
    void aConfiguredPathAndTypeWin() {
        assertThat(bind("path", tmp.toString()).source().path()).isEqualTo(tmp);
        assertThat(ConfigValidator.findProblems(bind("path", tmp.toString()))).isEmpty();

        var s3 = bind("type", "s3", "bucket", "backups").source();

        assertThat(s3.type()).isEqualTo(SourceType.S3);
        assertThat(s3.path()).isNull();
    }

    @Test
    void aMissingDirectorySaysThatTheSourceIsLocal() {
        List<String> problems =
                ConfigValidator.findProblems(bind("path", tmp.resolve("missing").toString()));

        assertThat(problems)
                .singleElement()
                .asString()
                .contains("not an existing directory")
                .contains("source.type is local");
    }

    @Test
    void otherTypesStillNeedTheirOptions() {
        assertThat(ConfigValidator.findProblems(bind("type", "s3")))
                .anyMatch(p -> p.contains("source.bucket is required"));
    }
}
