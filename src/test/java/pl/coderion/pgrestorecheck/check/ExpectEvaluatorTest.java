package pl.coderion.pgrestorecheck.check;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ExpectEvaluatorTest {

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "> 0|5|true",
                "> 0|0|false",
                ">= 5|5|true",
                "<= 3|4|false",
                "< 3|2|true",
                "= 0|0|true",
                "= 0|1|false",
                "== 0|0|true",
                "!= 1|2|true",
                "!= 1|1|false",
                "0|0|true",
                "42|42.0|true",
                ">0|1|true",
                "ok|ok|true",
                "ok|OK|false",
                "= ok|ok|true",
                "!= ok|fail|true",
                "true|t|true",
                "false|t|false"
            })
    void evaluates(String expect, String actual, boolean expected) {
        assertThat(ExpectEvaluator.matches(expect, actual)).isEqualTo(expected);
    }

    @Test
    void rejectsGarbage() {
        assertThatThrownBy(() -> ExpectEvaluator.matches("", "1"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ExpectEvaluator.matches("> abc", "5"))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
