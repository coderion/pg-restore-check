package pl.coderion.pgrestorecheck.check;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import pl.coderion.pgrestorecheck.report.RunReport.TableCount;

/**
 * Tells whether a restore produced anything at all. The dump of an empty (usually: the wrong)
 * database restores without an error, so the exit code alone does not show it.
 *
 * @param tables the tables of the restored database, for the report
 * @param check the outcome, always present so that the report shows that it was verified
 * @param warning something suspicious that does not fail the run, or {@code null}
 */
public record RestoredContents(List<TableCount> tables, CheckResult check, String warning) {

    public static final String CHECK_NAME = "contents";

    /** Opens a connection to another database of the restored server. */
    @FunctionalInterface
    public interface Connector {
        Connection connectTo(String database) throws SQLException;
    }

    /**
     * @param allowEmpty accept a database without tables or without rows
     */
    public static RestoredContents inspect(
            Connection connection, Connector connector, Duration queryTimeout, boolean allowEmpty) {
        long start = System.nanoTime();
        List<TableCount> tables;
        List<String> elsewhere = new ArrayList<>();
        try {
            tables = TableInventory.collect(connection, queryTimeout);
            if (tables.isEmpty()) {
                tables = collectElsewhere(connection, connector, queryTimeout, elsewhere);
            }
        } catch (SQLException e) {
            // not the same as "no tables": allow-empty does not accept it
            String message = "the restored tables could not be listed: " + e.getMessage();
            return new RestoredContents(
                    List.of(), result(CheckStatus.FAILED, start, message), null);
        }
        return evaluate(tables, elsewhere, allowEmpty, start);
    }

    /** An SQL dump may create and select its own database ({@code \connect}). */
    private static List<TableCount> collectElsewhere(
            Connection connection,
            Connector connector,
            Duration queryTimeout,
            List<String> databasesWithTables)
            throws SQLException {
        List<TableCount> tables = new ArrayList<>();
        for (String database : TableInventory.otherDatabases(connection, queryTimeout)) {
            try (Connection other = connector.connectTo(database)) {
                List<TableCount> found = TableInventory.collect(other, queryTimeout);
                if (!found.isEmpty()) {
                    databasesWithTables.add(database);
                }
                for (TableCount t : found) {
                    tables.add(new TableCount(database + "." + t.schema(), t.name(), t.rows()));
                }
            }
        }
        return tables;
    }

    /**
     * @param elsewhere the databases that hold the tables, if it is not the restored one
     */
    static RestoredContents evaluate(
            List<TableCount> tables, List<String> elsewhere, boolean allowEmpty, long start) {
        if (tables.isEmpty() && !allowEmpty) {
            String message =
                    "the backup was restored but contains no tables;"
                            + " was the right database dumped?"
                            + " (set allow-empty: true if this is expected)";
            return new RestoredContents(tables, result(CheckStatus.FAILED, start, message), null);
        }

        List<String> warnings = new ArrayList<>();
        if (!elsewhere.isEmpty()) {
            warnings.add(
                    "The restored tables are not in the checked database but in "
                            + String.join(", ", elsewhere)
                            + ", so the configured checks cannot see them"
                            + " (pg_dump --create and pg_dumpall select their own database).");
        }
        // a count that could not be read is null: then it is not known whether the table is empty
        boolean noRows = tables.stream().allMatch(t -> t.rows() != null && t.rows() == 0);
        if (noRows && !allowEmpty) {
            warnings.add("All restored tables are empty; was the backup made with --schema-only?");
        }
        String message = "tables: " + tables.size();
        return new RestoredContents(
                tables,
                result(CheckStatus.PASSED, start, message),
                warnings.isEmpty() ? null : String.join(" ", warnings));
    }

    private static CheckResult result(CheckStatus status, long start, String message) {
        return new CheckResult(
                CHECK_NAME, status, (System.nanoTime() - start) / 1_000_000, message);
    }
}
