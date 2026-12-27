package pl.coderion.pgrestorecheck.check;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;

import pl.coderion.pgrestorecheck.report.RunReport.TableCount;

/**
 * Tells whether a restore produced anything at all. The dump of an empty (usually: the wrong)
 * database restores without an error, so the exit code alone does not show it.
 *
 * @param tables the tables of the restored database, for the report
 * @param failure a failed check, or {@code null} if the contents are acceptable
 * @param warning something suspicious that does not fail the run, or {@code null}
 */
public record RestoredContents(List<TableCount> tables, CheckResult failure, String warning) {

    public static final String CHECK_NAME = "contents";

    /**
     * @param allowEmpty accept a database without tables or without rows
     */
    public static RestoredContents inspect(
            Connection connection, Duration queryTimeout, boolean allowEmpty) {
        List<TableCount> tables;
        try {
            tables = TableInventory.collect(connection, queryTimeout);
        } catch (SQLException e) {
            // not the same as "no tables": allow-empty does not accept it
            return new RestoredContents(
                    List.of(),
                    failed(
                            "the tables of the restored database could not be listed: "
                                    + e.getMessage()),
                    null);
        }
        return evaluate(tables, allowEmpty);
    }

    static RestoredContents evaluate(List<TableCount> tables, boolean allowEmpty) {
        if (allowEmpty) {
            return new RestoredContents(tables, null, null);
        }
        if (tables.isEmpty()) {
            return new RestoredContents(
                    tables,
                    failed(
                            "the backup was restored but contains no tables;"
                                    + " was the right database dumped?"
                                    + " (set allow-empty: true if this is expected)"),
                    null);
        }
        // a count that could not be read is null: then it is not known whether the table is empty
        boolean noRows = tables.stream().allMatch(t -> t.rows() != null && t.rows() == 0);
        return new RestoredContents(
                tables,
                null,
                noRows
                        ? "All tables of the restored database are empty;"
                                + " was the backup made with --schema-only?"
                        : null);
    }

    private static CheckResult failed(String message) {
        return new CheckResult(CHECK_NAME, CheckStatus.FAILED, 0, message);
    }
}
