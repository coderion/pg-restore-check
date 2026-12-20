package pl.coderion.pgrestorecheck.check;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

import pl.coderion.pgrestorecheck.config.RestoreCheckProperties.CheckSpec;

/** Creates the checks that ship with the tool from a {@link CheckSpec}. */
public class BuiltInCheckProvider implements CheckProvider {

    @Override
    public Collection<Check> create(CheckSpec spec) {
        List<Check> checks = new ArrayList<>();
        if (spec.table() != null) {
            checks.add(
                    new TableRowsCheck(
                            spec.table(), spec.minRows(), spec.maxRows(), spec.maxDropPercent()));
            if (spec.freshnessColumn() != null) {
                checks.add(
                        new FreshnessCheck(
                                spec.table(), spec.freshnessColumn(), spec.freshnessMaxAge()));
            }
        }
        if (spec.sql() != null) {
            String name = spec.name() != null ? spec.name() : "sql: " + abbreviate(spec.sql());
            checks.add(new CustomSqlCheck(name, spec.sql(), spec.expect()));
        }
        if (Boolean.TRUE.equals(spec.foreignKeys())) {
            checks.add(new ForeignKeyCheck());
        }
        if (!spec.indexes().isEmpty()) {
            checks.add(new ExpectedObjectsCheck(ExpectedObjectsCheck.Kind.INDEX, spec.indexes()));
        }
        if (!spec.constraints().isEmpty()) {
            checks.add(
                    new ExpectedObjectsCheck(
                            ExpectedObjectsCheck.Kind.CONSTRAINT, spec.constraints()));
        }
        return checks;
    }

    private static String abbreviate(String sql) {
        String oneLine = sql.replaceAll("\\s+", " ").trim();
        return oneLine.length() <= 60 ? oneLine : oneLine.substring(0, 57) + "...";
    }
}
