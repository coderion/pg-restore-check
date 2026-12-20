package pl.coderion.pgrestorecheck.check;

import java.sql.ResultSet;
import java.sql.Statement;

/** Connects and runs a trivial query. Always the first check. */
public final class ConnectivityCheck implements Check {

    @Override
    public String name() {
        return "connectivity";
    }

    @Override
    public CheckOutcome run(CheckContext ctx) throws Exception {
        try (Statement st = ctx.statement();
                ResultSet rs = st.executeQuery("select current_database(), version()")) {
            rs.next();
            return CheckOutcome.pass("connected to '" + rs.getString(1) + "'");
        }
    }
}
