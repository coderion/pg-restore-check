package pl.coderion.pgrestorecheck.check;

import java.util.List;

import org.junit.jupiter.api.Test;

import pl.coderion.pgrestorecheck.report.RunReport.TableCount;

import static org.assertj.core.api.Assertions.assertThat;

class RestoredContentsTest {

    private static TableCount table(String name, Long rows) {
        return new TableCount("public", name, rows);
    }

    @Test
    void aDatabaseWithoutTablesFails() {
        RestoredContents contents = RestoredContents.evaluate(List.of(), false);
        assertThat(contents.failure().status()).isEqualTo(CheckStatus.FAILED);
        assertThat(contents.failure().message()).contains("no tables").contains("allow-empty");
    }

    @Test
    void onlyEmptyTablesAreAWarning() {
        var tables = List.of(table("a", 0L), table("b", 0L));
        RestoredContents contents = RestoredContents.evaluate(tables, false);
        assertThat(contents.failure()).isNull();
        assertThat(contents.warning()).contains("empty");
    }

    @Test
    void anyRowOrUnknownCountIsAccepted() {
        for (Long rows : new Long[] {1L, null}) {
            var tables = List.of(table("a", 0L), table("b", rows));
            RestoredContents contents = RestoredContents.evaluate(tables, false);
            assertThat(contents.failure()).isNull();
            assertThat(contents.warning()).isNull();
        }
    }

    @Test
    void allowEmptyAcceptsBoth() {
        for (var tables : List.of(List.<TableCount>of(), List.of(table("a", 0L)))) {
            RestoredContents contents = RestoredContents.evaluate(tables, true);
            assertThat(contents.failure()).isNull();
            assertThat(contents.warning()).isNull();
        }
    }
}
