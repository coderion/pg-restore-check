package pl.coderion.pgrestorecheck.check;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import pl.coderion.pgrestorecheck.report.RunReport.TableCount;

/**
 * Lists the user tables of the restored database with their exact row counts, for the report. It
 * never fails the run: problems are logged and the affected counts are left empty.
 */
public final class TableInventory {

    private static final Logger log = LoggerFactory.getLogger(TableInventory.class);

    /**
     * Ordinary and partitioned tables outside the system schemas. Partitions are not listed on
     * their own: the count of the partitioned parent already includes them.
     */
    private static final String LIST_TABLES =
            """
            select n.nspname, c.relname
            from pg_class c
            join pg_namespace n on n.oid = c.relnamespace
            where c.relkind in ('r', 'p')
              and not c.relispartition
              and n.nspname not in ('pg_catalog', 'information_schema')
              and n.nspname not like 'pg\\_toast%'
              and n.nspname not like 'pg\\_temp%'
            order by n.nspname, c.relname
            """;

    private TableInventory() {}

    /**
     * @return the tables ordered by schema and name; empty if the list could not be read
     */
    public static List<TableCount> collect(Connection connection, Duration queryTimeout) {
        List<String[]> names = new ArrayList<>();
        int timeout = (int) Math.max(1, queryTimeout.toSeconds());
        try (Statement st = connection.createStatement()) {
            st.setQueryTimeout(timeout);
            try (ResultSet rs = st.executeQuery(LIST_TABLES)) {
                while (rs.next()) {
                    names.add(new String[] {rs.getString(1), rs.getString(2)});
                }
            }
        } catch (SQLException e) {
            log.warn("Could not list the tables of the restored database: {}", e.getMessage());
            return List.of();
        }

        List<TableCount> tables = new ArrayList<>(names.size());
        for (String[] n : names) {
            tables.add(new TableCount(n[0], n[1], count(connection, n[0], n[1], timeout)));
        }
        return tables;
    }

    private static Long count(Connection connection, String schema, String table, int timeout) {
        String sql =
                "select count(*) from "
                        + SqlIdentifiers.quote(schema)
                        + "."
                        + SqlIdentifiers.quote(table);
        try (Statement st = connection.createStatement()) {
            st.setQueryTimeout(timeout);
            try (ResultSet rs = st.executeQuery(sql)) {
                return rs.next() ? rs.getLong(1) : null;
            }
        } catch (SQLException e) {
            log.warn("Could not count the rows of {}.{}: {}", schema, table, e.getMessage());
            return null;
        }
    }
}
