package pl.coderion.pgrestorecheck.restore;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.List;
import java.util.Properties;

/** A restored, running database. Closing it destroys the container and its volumes. */
public final class RestoredDatabase implements AutoCloseable {

    private final String jdbcUrl;
    private final String user;
    private final String password;
    private final Runnable cleanup;
    private final long startupMillis;
    private final long restoreMillis;
    private final String serverVersion;
    private final List<String> warnings;

    public RestoredDatabase(
            String jdbcUrl,
            String user,
            String password,
            Runnable cleanup,
            long startupMillis,
            long restoreMillis,
            String serverVersion,
            List<String> warnings) {
        this.jdbcUrl = jdbcUrl;
        this.user = user;
        this.password = password;
        this.cleanup = cleanup;
        this.startupMillis = startupMillis;
        this.restoreMillis = restoreMillis;
        this.serverVersion = serverVersion;
        this.warnings = List.copyOf(warnings);
    }

    public Connection connect() throws SQLException {
        return connect(jdbcUrl);
    }

    /** Connects to another database of the same server. */
    public Connection connectTo(String database) throws SQLException {
        String server = jdbcUrl.substring(0, jdbcUrl.lastIndexOf('/') + 1);
        return connect(server + encode(database));
    }

    private static String encode(String database) {
        return URLEncoder.encode(database, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private Connection connect(String url) throws SQLException {
        Properties props = new Properties();
        props.setProperty("user", user);
        props.setProperty("password", password);
        props.setProperty("connectTimeout", "15");
        props.setProperty("ApplicationName", "pg-restore-check");
        return DriverManager.getConnection(url, props);
    }

    public long startupMillis() {
        return startupMillis;
    }

    public long restoreMillis() {
        return restoreMillis;
    }

    public String serverVersion() {
        return serverVersion;
    }

    public List<String> warnings() {
        return warnings;
    }

    @Override
    public void close() {
        cleanup.run();
    }
}
