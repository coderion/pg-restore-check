package pl.coderion.pgrestorecheck.config;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.util.unit.DataSize;

import pl.coderion.pgrestorecheck.TestConfig;
import pl.coderion.pgrestorecheck.config.RestoreCheckProperties.ConnectMode;
import pl.coderion.pgrestorecheck.config.RestoreCheckProperties.Mode;
import pl.coderion.pgrestorecheck.config.RestoreCheckProperties.SourceType;

import static org.assertj.core.api.Assertions.assertThat;

class ConfigBindingTest {

    private static final String YAML =
            """
            pg-restore-check:
              mode: scheduled
              schedule: "0 0 3 * * SUN"
              report-dir: ./reports
              source:
                type: http
                url: https://backup.example.com/db-latest.dump
                auth:
                  header: Authorization
                  value-from-env: BACKUP_TOKEN
                checksum-url: https://backup.example.com/db-latest.dump.sha256
                max-age: 26h
                max-size: 5GB
              targets:
                - name: production
                  image: postgres:16.4
                  extensions: [pgcrypto]
                  shm-size: 1GB
                - name: upgrade-candidate
                  image: postgres:17
              checks:
                - table: patients
                  min-rows: 1000
                - sql: "select count(*) from visits where date > now() - interval '7 days'"
                  expect: "> 0"
              notify:
                google-chat-webhook-env: GCHAT_WEBHOOK
              metrics:
                table-rows: [public.patients, audit.log]
            """;

    private static RestoreCheckProperties bindYaml(String yaml) throws Exception {
        var sources =
                new YamlPropertySourceLoader().load("test", new ByteArrayResource(yaml.getBytes()));
        var env = new StandardEnvironment();
        sources.forEach(env.getPropertySources()::addLast);
        return new Binder(ConfigurationPropertySources.get(env))
                .bind("pg-restore-check", RestoreCheckProperties.class)
                .get();
    }

    @Test
    void bindsAllowEmpty() throws Exception {
        assertThat(bindYaml(YAML + "  allow-empty: true\n").allowEmpty()).isTrue();
    }

    @Test
    void bindsTheDocumentedExample() throws Exception {
        RestoreCheckProperties p = bindYaml(YAML);

        assertThat(p.mode()).isEqualTo(Mode.SCHEDULED);
        assertThat(p.allowEmpty()).isFalse();
        assertThat(p.source().type()).isEqualTo(SourceType.HTTP);
        assertThat(p.source().maxAge()).isEqualTo(Duration.ofHours(26));
        assertThat(p.source().maxSize().toGigabytes()).isEqualTo(5);
        assertThat(p.source().auth().valueFromEnv()).isEqualTo("BACKUP_TOKEN");
        assertThat(p.source().allowInsecureHttp()).isFalse();
        assertThat(p.targets())
                .extracting("name")
                .containsExactly("production", "upgrade-candidate");
        assertThat(p.targets().get(0).extensions()).containsExactly("pgcrypto");
        assertThat(p.targets().get(0).startupTimeout()).isEqualTo(Duration.ofMinutes(2));
        assertThat(p.targets().get(0).shmSize()).isEqualTo(DataSize.ofGigabytes(1));
        assertThat(p.targets().get(1).shmSize()).isEqualTo(DataSize.ofMegabytes(256));
        assertThat(p.checks().get(0).minRows()).isEqualTo(1000);
        assertThat(p.checks().get(1).expect()).isEqualTo("> 0");
        assertThat(p.notifications().googleChatWebhookEnv()).isEqualTo("GCHAT_WEBHOOK");
        assertThat(p.metrics().tableRows()).containsExactly("public.patients", "audit.log");
        assertThat(p.docker().connectMode()).isEqualTo(ConnectMode.AUTO);
        assertThat(ConfigValidator.findProblems(p)).isEmpty();
    }

    @Test
    void exposesNoTableMetricsUnlessConfigured() throws Exception {
        RestoreCheckProperties p =
                bindYaml(
                        """
                        pg-restore-check:
                          source: {type: s3, bucket: b}
                          targets: [{image: "postgres:16"}]
                        """);
        assertThat(p.metrics().tableRows()).isEmpty();
    }

    @Test
    void defaultsTargetNameToImage() throws Exception {
        RestoreCheckProperties p =
                bindYaml(
                        """
                        pg-restore-check:
                          source: {type: s3, bucket: b}
                          targets: [{image: "postgres:16"}]
                        """);
        assertThat(p.targets().get(0).name()).isEqualTo("postgres:16");
        assertThat(p.mode()).isEqualTo(Mode.RUN_ONCE);
    }

    @Test
    void reportsEveryProblemAtOnce(@TempDir Path dir) throws Exception {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("pg-restore-check.mode", "scheduled");
        m.put("pg-restore-check.source.type", "local");
        m.put("pg-restore-check.source.path", dir.resolve("missing").toString());
        m.put("pg-restore-check.targets[0].name", "a");
        m.put("pg-restore-check.targets[1].name", "a");
        m.put("pg-restore-check.checks[0].sql", "select 1");
        m.put("pg-restore-check.checks[1].min-rows", "5");
        m.put("pg-restore-check.schedule", "nonsense");

        var problems = ConfigValidator.findProblems(TestConfig.bind(m));

        assertThat(problems)
                .anyMatch(s -> s.contains("not an existing directory"))
                .anyMatch(s -> s.contains("'image' is required"))
                .anyMatch(s -> s.contains("duplicate target name"))
                .anyMatch(s -> s.contains("'expect' is required"))
                .anyMatch(s -> s.contains("'table' is required"))
                .anyMatch(s -> s.contains("cron"));
    }

    @Test
    void rejectsSharedMemoryBelowOneMegabyte(@TempDir Path dir) {
        for (String size : new String[] {"512", "0", "-1MB"}) {
            Map<String, Object> m =
                    Map.of(
                            "pg-restore-check.source.type",
                            "local",
                            "pg-restore-check.source.path",
                            dir.toString(),
                            "pg-restore-check.targets[0].image",
                            "postgres:16",
                            "pg-restore-check.targets[0].shm-size",
                            size);
            assertThat(ConfigValidator.findProblems(TestConfig.bind(m)))
                    .as(size)
                    .singleElement()
                    .asString()
                    .contains("shm-size must be at least 1MB");
        }
    }

    @Test
    void acceptsMinimalLocalConfig(@TempDir Path dir) {
        Map<String, Object> m =
                Map.of(
                        "pg-restore-check.source.type", "local",
                        "pg-restore-check.source.path", dir.toString(),
                        "pg-restore-check.targets[0].image", "postgres:16");
        assertThat(Files.isDirectory(dir)).isTrue();
        assertThat(ConfigValidator.findProblems(TestConfig.bind(m))).isEmpty();
    }
}
