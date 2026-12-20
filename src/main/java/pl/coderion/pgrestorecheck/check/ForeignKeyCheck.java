package pl.coderion.pgrestorecheck.check;

import java.sql.Array;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

/**
 * Verifies every foreign key of the restored database by looking for child rows without a parent
 * (MATCH SIMPLE semantics: rows with a NULL in the key are ignored).
 */
public final class ForeignKeyCheck implements Check {

    private static final String LIST_FKS =
            """
            select c.conname,
                   c.conrelid::regclass::text as child,
                   c.confrelid::regclass::text as parent,
                   (select array_agg(a.attname::text order by k.ord)
                      from unnest(c.conkey) with ordinality k(attnum, ord)
                      join pg_attribute a on a.attrelid = c.conrelid and a.attnum = k.attnum) as child_cols,
                   (select array_agg(a.attname::text order by k.ord)
                      from unnest(c.confkey) with ordinality k(attnum, ord)
                      join pg_attribute a on a.attrelid = c.confrelid and a.attnum = k.attnum) as parent_cols
              from pg_constraint c
              join pg_namespace n on n.oid = c.connamespace
             where c.contype = 'f' and n.nspname not in ('pg_catalog', 'information_schema')
             order by 2, 1
            """;

    @Override
    public String name() {
        return "foreign-keys";
    }

    @Override
    public CheckOutcome run(CheckContext ctx) throws Exception {
        record Fk(
                String name,
                String child,
                String parent,
                List<String> childCols,
                List<String> parentCols) {}
        List<Fk> fks = new ArrayList<>();
        try (Statement st = ctx.statement();
                ResultSet rs = st.executeQuery(LIST_FKS)) {
            while (rs.next()) {
                fks.add(
                        new Fk(
                                rs.getString(1),
                                rs.getString(2),
                                rs.getString(3),
                                toList(rs.getArray(4)),
                                toList(rs.getArray(5))));
            }
        }
        List<String> violations = new ArrayList<>();
        for (Fk fk : fks) {
            String notNull =
                    fk.childCols().stream()
                            .map(c -> "c." + SqlIdentifiers.quote(c) + " is not null")
                            .collect(Collectors.joining(" and "));
            String join =
                    java.util.stream.IntStream.range(0, fk.childCols().size())
                            .mapToObj(i ->
                                    "p."
                                            + SqlIdentifiers.quote(fk.parentCols().get(i))
                                            + " = c."
                                            + SqlIdentifiers.quote(fk.childCols().get(i)))
                            .collect(Collectors.joining(" and "));
            String sql =
                    "select count(*) from "
                            + fk.child()
                            + " c where "
                            + notNull
                            + " and not exists (select 1 from "
                            + fk.parent()
                            + " p where "
                            + join
                            + ")";
            try (Statement st = ctx.statement();
                    ResultSet rs = st.executeQuery(sql)) {
                rs.next();
                long orphans = rs.getLong(1);
                if (orphans > 0) {
                    violations.add(
                            fk.name() + " on " + fk.child() + ": " + orphans + " orphaned rows");
                }
            }
        }
        if (!violations.isEmpty()) {
            return CheckOutcome.fail("foreign key violations: " + String.join("; ", violations));
        }
        return CheckOutcome.pass(fks.size() + " foreign keys verified");
    }

    private static List<String> toList(Array array) throws Exception {
        return List.of((String[]) array.getArray());
    }
}
