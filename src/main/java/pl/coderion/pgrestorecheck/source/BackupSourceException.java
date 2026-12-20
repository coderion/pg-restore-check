package pl.coderion.pgrestorecheck.source;

/** The backup could not be located or downloaded. Messages never contain secrets or signed URLs. */
public class BackupSourceException extends RuntimeException {

    public BackupSourceException(String message) {
        super(message);
    }

    public BackupSourceException(String message, Throwable cause) {
        super(message, cause);
    }
}
