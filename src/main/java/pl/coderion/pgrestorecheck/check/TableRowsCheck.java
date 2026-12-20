package pl.coderion.pgrestorecheck.check;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

/**
 * Row count of a table within {@code min-rows}/{@code max-rows}, and optionally not dropping by
 * more than {@code max-drop-percent} compared to the previous successful run.
 */
public final class TableRowsCheck implements Check {

    private final String table;
    private final Long minRows;
    private final Long maxRows;
    private final Double maxDropPercent;

    public TableRowsCheck(String table, Long minRows, Long maxRows, Double maxDropPercent) {
        this.table = table;
        this.minRows = minRows;
        this.maxRows = maxRows;
        this.maxDropPercent = maxDropPercent;
        SqlIdentifiers.quoteQualified(table); // fail early on invalid names
    }

    @Override
    public String name() {
        return "table-rows: " + table;
    }

    @Override
    public CheckOutcome run(CheckContext ctx) throws Exception {
        long rows;
        try (Statement st = ctx.statement();
                ResultSet rs =
                        st.executeQuery(
                                "select count(*) from " + SqlIdentifiers.quoteQualified(table))) {
            rs.next();
            rows = rs.getLong(1);
        } catch (SQLException e) {
            if ("42P01".equals(e.getSQLState())) {
                return CheckOutcome.fail("table " + table + " does not exist");
            }
            throw e;
        }
        ctx.observeRowCount(table, rows);

        if (minRows != null && rows < minRows) {
            return CheckOutcome.fail(rows + " rows, expected at least " + minRows);
        }
        if (maxRows != null && rows > maxRows) {
            return CheckOutcome.fail(rows + " rows, expected at most " + maxRows);
        }
        String trend = "";
        if (maxDropPercent != null) {
            Long previous = ctx.previousRowCounts().get(table);
            if (previous == null) {
                trend = " (no previous run to compare with)";
            } else if (previous > 0) {
                double drop = (previous - rows) * 100.0 / previous;
                if (drop > maxDropPercent) {
                    return CheckOutcome.fail(
                            String.format(
                                    java.util.Locale.ROOT,
                                    "%d rows, down %.1f%% from %d in the previous run "
                                            + "(allowed: %.1f%%)",
                                    rows,
                                    drop,
                                    previous,
                                    maxDropPercent));
                }
                trend = String.format(java.util.Locale.ROOT, " (previous run: %d)", previous);
            }
        }
        return CheckOutcome.pass(rows + " rows" + trend);
    }
}
