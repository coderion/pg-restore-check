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
                .contains("the source is local");
    }

    @Test
    void aRemoteSourceWithoutItsTypeIsNotReplacedByLocalFiles() {
        for (String[] option :
                new String[][] {
                    {"bucket", "backups"},
                    {"url", "https://backups.example.com/db.dump"},
                    {"host", "backup.example.com"},
                    {"remote-dir", "/srv/backups"},
                    {"endpoint", "https://minio.example.com"},
                    {"auth.value-from-env", "TOKEN"}
                }) {
            var properties = bind(option);

            assertThat(properties.source().type()).as(option[0]).isNull();
            assertThat(ConfigValidator.findProblems(properties))
                    .as(option[0])
                    .singleElement()
                    .asString()
                    .startsWith("source.type is required");
        }
    }

    @Test
    void anEmptyTypeOrRemoteOptionCountsAsNotSet() {
        var source = bind("type", "", "bucket", "", "host", "").source();

        assertThat(source.type()).isEqualTo(SourceType.LOCAL);
        assertThat(source.path()).isEqualTo(Path.of("/backups"));
        assertThat(bind("type", "", "bucket", "backups").source().type()).isNull();
    }

    @Test
    void anExplicitLocalSourceStillNeedsItsPath() {
        assertThat(ConfigValidator.findProblems(bind("type", "local")))
                .containsExactly("source.path is required for the local source");
    }

    @Test
    void otherTypesStillNeedTheirOptions() {
        assertThat(ConfigValidator.findProblems(bind("type", "s3")))
                .anyMatch(p -> p.contains("source.bucket is required"));
    }
}
