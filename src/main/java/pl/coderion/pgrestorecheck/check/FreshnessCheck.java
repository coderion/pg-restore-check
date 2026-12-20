package pl.coderion.pgrestorecheck.check;

import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Duration;

/** The newest value of a date/timestamp column must not be older than {@code max-age}. */
public final class FreshnessCheck implements Check {

    private final String table;
    private final String column;
    private final Duration maxAge;

    public FreshnessCheck(String table, String column, Duration maxAge) {
        this.table = table;
        this.column = column;
        this.maxAge = maxAge;
        SqlIdentifiers.quoteQualified(table);
        SqlIdentifiers.quote(column);
        if (!column.matches("[A-Za-z_][A-Za-z0-9_$]*")) {
            throw new IllegalArgumentException("Invalid identifier: " + column);
        }
    }

    @Override
    public String name() {
        return "freshness: " + table + "." + column;
    }

    @Override
    public CheckOutcome run(CheckContext ctx) throws Exception {
        String col = SqlIdentifiers.quote(column);
        String sql =
                "select extract(epoch from now() - max("
                        + col
                        + ")::timestamptz), max("
                        + col
                        + ")::text from "
                        + SqlIdentifiers.quoteQualified(table);
        try (Statement st = ctx.statement();
                ResultSet rs = st.executeQuery(sql)) {
            rs.next();
            String newest = rs.getString(2);
            if (newest == null) {
                return CheckOutcome.fail("no rows with a value in " + table + "." + column);
            }
            Duration age = Duration.ofSeconds((long) rs.getDouble(1));
            if (age.compareTo(maxAge) > 0) {
                return CheckOutcome.fail(
                        "newest value " + newest + " is " + age + " old, allowed " + maxAge);
            }
            return CheckOutcome.pass("newest value " + newest + " (" + age + " old)");
        }
    }
}
