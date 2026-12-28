package pl.coderion.pgrestorecheck.check;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;

import org.junit.jupiter.api.Test;

import pl.coderion.pgrestorecheck.report.RunReport.TableCount;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class RestoredContentsTest {

    private static TableCount table(String name, Long rows) {
        return new TableCount("public", name, rows);
    }

    private static RestoredContents evaluate(List<TableCount> tables, boolean allowEmpty) {
        return RestoredContents.evaluate(tables, List.of(), allowEmpty, System.nanoTime());
    }

    @Test
    void aDatabaseWithoutTablesFails() {
        CheckResult check = evaluate(List.of(), false).check();
        assertThat(check.status()).isEqualTo(CheckStatus.FAILED);
        assertThat(check.message()).contains("no tables").contains("allow-empty");
    }

    @Test
    void onlyEmptyTablesAreAWarning() {
        RestoredContents contents = evaluate(List.of(table("a", 0L), table("b", 0L)), false);
        assertThat(contents.check().status()).isEqualTo(CheckStatus.PASSED);
        assertThat(contents.warning()).contains("empty");
    }

    @Test
    void anyRowOrUnknownCountIsAccepted() {
        for (Long rows : new Long[] {1L, null}) {
            RestoredContents contents = evaluate(List.of(table("a", 0L), table("b", rows)), false);
            assertThat(contents.check().status()).isEqualTo(CheckStatus.PASSED);
            assertThat(contents.check().message()).contains("2");
            assertThat(contents.warning()).isNull();
        }
    }

    @Test
    void allowEmptyAcceptsBoth() {
        for (var tables : List.of(List.<TableCount>of(), List.of(table("a", 0L)))) {
            RestoredContents contents = evaluate(tables, true);
            assertThat(contents.check().status()).isEqualTo(CheckStatus.PASSED);
            assertThat(contents.warning()).isNull();
        }
    }

    @Test
    void tablesInAnotherDatabaseAreAWarning() {
        var tables = List.of(table("a", 5L));
        RestoredContents contents =
                RestoredContents.evaluate(tables, List.of("appdb"), false, System.nanoTime());
        assertThat(contents.check().status()).isEqualTo(CheckStatus.PASSED);
        assertThat(contents.warning()).contains("appdb");
    }

    @Test
    void anUnreadableTableListFailsEvenWithAllowEmpty() throws Exception {
        Connection connection = mock(Connection.class);
        when(connection.createStatement()).thenThrow(new SQLException("connection lost"));
        for (boolean allowEmpty : new boolean[] {false, true}) {
            CheckResult check =
                    RestoredContents.inspect(
                                    connection, db -> connection, Duration.ofSeconds(1), allowEmpty)
                            .check();
            assertThat(check.status()).isEqualTo(CheckStatus.FAILED);
            assertThat(check.message()).contains("could not be listed").contains("connection lost");
        }
    }
}
