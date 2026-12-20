package pl.coderion.pgrestorecheck.check;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.List;

/** Expected indexes or constraints exist (by name, optionally {@code schema.name}). */
public final class ExpectedObjectsCheck implements Check {

    public enum Kind {
        INDEX(
                "indexes",
                "select 1 from pg_indexes where indexname = ? and (?::text is null or schemaname = ?)"),
        CONSTRAINT(
                "constraints",
                "select 1 from pg_constraint c join pg_namespace n on n.oid = c.connamespace "
                        + "where c.conname = ? and (?::text is null or n.nspname = ?)");

        private final String label;
        private final String sql;

        Kind(String label, String sql) {
            this.label = label;
            this.sql = sql;
        }
    }

    private final Kind kind;
    private final List<String> names;

    public ExpectedObjectsCheck(Kind kind, List<String> names) {
        this.kind = kind;
        this.names = names;
    }

    @Override
    public String name() {
        return "expected-" + kind.label;
    }

    @Override
    public CheckOutcome run(CheckContext ctx) throws Exception {
        List<String> missing = new ArrayList<>();
        try (PreparedStatement ps = ctx.connection().prepareStatement(kind.sql)) {
            for (String qualified : names) {
                int dot = qualified.indexOf('.');
                String schema = dot > 0 ? qualified.substring(0, dot) : null;
                String name = dot > 0 ? qualified.substring(dot + 1) : qualified;
                ps.setString(1, name);
                ps.setString(2, schema);
                ps.setString(3, schema);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        missing.add(qualified);
                    }
                }
            }
        }
        return missing.isEmpty()
                ? CheckOutcome.pass(names.size() + " " + kind.label + " present")
                : CheckOutcome.fail("missing " + kind.label + ": " + String.join(", ", missing));
    }
}
