package pl.coderion.pgrestorecheck.restore;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class TunnelInitdbArgsTest {

    private static String args(String targetArgs, String... imageEnv) {
        return DockerDatabaseRestorer.tunnelInitdbArgs(imageEnv, targetArgs);
    }

    @Test
    void asksForScramOnCurrentVersionsAndWhenTheVersionIsUnknown() {
        assertThat(args(null, "PG_MAJOR=17")).isEqualTo("--auth-host=scram-sha-256");
        assertThat(args(null, "PG_MAJOR=10")).isEqualTo("--auth-host=scram-sha-256");
        assertThat(args(null)).isEqualTo("--auth-host=scram-sha-256");
    }

    @Test
    void asksForMd5BeforeScramExisted() {
        assertThat(args(null, "PG_MAJOR=9.6")).isEqualTo("--auth-host=md5");
        assertThat(args(null, "PG_MAJOR=9")).isEqualTo("--auth-host=md5");
    }

    @Test
    void keepsTheArgumentsOfTheImageUnlessTheTargetHasItsOwn() {
        String image = "POSTGRES_INITDB_ARGS=--data-checksums";

        assertThat(args(null, image)).isEqualTo("--data-checksums --auth-host=scram-sha-256");
        assertThat(args("--locale=C", image)).isEqualTo("--locale=C --auth-host=scram-sha-256");
    }

    @Test
    void thePasswordCannotBeSwitchedOff() {
        // initdb takes the last of the flags
        assertThat(args("-A trust")).endsWith(" --auth-host=scram-sha-256");
        assertThat(args(null, "POSTGRES_INITDB_ARGS=--auth=trust"))
                .endsWith(" --auth-host=scram-sha-256");
    }
}
