package pl.coderion.pgrestorecheck.restore;

import java.util.List;

/** The database could not be restored into the target container. */
public class RestoreException extends RuntimeException {

    private final long restoreMillis;
    private final String serverVersion;
    private final List<String> warnings;

    public RestoreException(String message) {
        this(message, 0, null, List.of(), null);
    }

    public RestoreException(
            String message,
            long restoreMillis,
            String serverVersion,
            List<String> warnings,
            Throwable cause) {
        super(message, cause);
        this.restoreMillis = restoreMillis;
        this.serverVersion = serverVersion;
        this.warnings = List.copyOf(warnings);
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
}
