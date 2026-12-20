package pl.coderion.pgrestorecheck.check;

import java.sql.ResultSet;
import java.sql.Statement;

/**
 * Runs a query and compares the first column of the first row with an expectation such as {@code ">
 * 0"}.
 */
public final class CustomSqlCheck implements Check {

    private final String name;
    private final String sql;
    private final String expect;

    public CustomSqlCheck(String name, String sql, String expect) {
        this.name = name;
        this.sql = sql;
        this.expect = expect;
        ExpectEvaluator.matches(
                expect, "0"); // validates the expression syntax early (result ignored)
    }

    @Override
    public String name() {
        return name;
    }

    @Override
    public CheckOutcome run(CheckContext ctx) throws Exception {
        ctx.connection().setReadOnly(true);
        try (Statement st = ctx.statement();
                ResultSet rs = st.executeQuery(sql)) {
            if (!rs.next()) {
                return CheckOutcome.fail("query returned no rows");
            }
            String actual = rs.getString(1);
            boolean ok = ExpectEvaluator.matches(expect, actual);
            return ok
                    ? CheckOutcome.pass("result " + actual + " satisfies '" + expect + "'")
                    : CheckOutcome.fail("result " + actual + " does not satisfy '" + expect + "'");
        } finally {
            ctx.connection().setReadOnly(false);
        }
    }
}
