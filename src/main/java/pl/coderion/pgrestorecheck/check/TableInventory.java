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
 * Lists the user tables of the restored database with their exact row counts, for the report. A
 * table that cannot be counted does not fail the run: the problem is logged and its count is empty.
 */
public final class TableInventory {

    private static final Logger log = LoggerFactory.getLogger(TableInventory.class);

    /**
     * Ordinary and partitioned tables outside the system schemas. Partitions are not listed on
     * their own: the count of the partitioned parent already includes them. Tables that belong to
     * an extension (such as spatial_ref_sys of PostGIS) are not data from the backup.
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
              and not exists (
                select 1 from pg_depend d
                where d.classid = 'pg_class'::regclass and d.objid = c.oid and d.deptype = 'e')
            order by n.nspname, c.relname
            """;

    /** The other databases a dump may have created, for example {@code pg_dump --create}. */
    private static final String LIST_OTHER_DATABASES =
            """
            select datname
            from pg_database
            where not datistemplate and datallowconn and datname <> current_database()
            order by datname
            """;

    private TableInventory() {}

    static List<String> otherDatabases(Connection connection, Duration queryTimeout)
            throws SQLException {
        List<String> names = new ArrayList<>();
        try (Statement st = connection.createStatement()) {
            st.setQueryTimeout((int) Math.max(1, queryTimeout.toSeconds()));
            try (ResultSet rs = st.executeQuery(LIST_OTHER_DATABASES)) {
                while (rs.next()) {
                    names.add(rs.getString(1));
                }
            }
        }
        return names;
    }

    /**
     * @return the tables ordered by schema and name
     * @throws SQLException if the list could not be read
     */
    public static List<TableCount> collect(Connection connection, Duration queryTimeout)
            throws SQLException {
        List<String[]> names = new ArrayList<>();
        int timeout = (int) Math.max(1, queryTimeout.toSeconds());
        try (Statement st = connection.createStatement()) {
            st.setQueryTimeout(timeout);
            try (ResultSet rs = st.executeQuery(LIST_TABLES)) {
                while (rs.next()) {
                    names.add(new String[] {rs.getString(1), rs.getString(2)});
                }
            }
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
