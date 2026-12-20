package pl.coderion.pgrestorecheck.check;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.Map;
import java.util.TreeMap;

/**
 * Everything a {@link Check} may use: a read-only JDBC connection to the restored database and the
 * row counts observed in the previous successful run.
 */
public final class CheckContext {

    private final Connection connection;
    private final String targetName;
    private final Map<String, Long> previousRowCounts;
    private final Map<String, Long> observedRowCounts = new TreeMap<>();
    private final Duration queryTimeout;

    public CheckContext(
            Connection connection,
            String targetName,
            Map<String, Long> previousRowCounts,
            Duration queryTimeout) {
        this.connection = connection;
        this.targetName = targetName;
        this.previousRowCounts = previousRowCounts;
        this.queryTimeout = queryTimeout;
    }

    public Connection connection() {
        return connection;
    }

    public String targetName() {
        return targetName;
    }

    /** Row counts per table from the previous successful run for this target (empty if none). */
    public Map<String, Long> previousRowCounts() {
        return previousRowCounts;
    }

    /** Checks record the row counts they observe so they can be stored after a successful run. */
    public void observeRowCount(String table, long rows) {
        observedRowCounts.put(table, rows);
    }

    public Map<String, Long> observedRowCounts() {
        return observedRowCounts;
    }

    /** Creates a statement with the configured timeout. */
    public Statement statement() throws SQLException {
        Statement st = connection.createStatement();
        st.setQueryTimeout((int) Math.max(1, queryTimeout.toSeconds()));
        return st;
    }
}
