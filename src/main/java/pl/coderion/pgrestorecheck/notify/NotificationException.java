package pl.coderion.pgrestorecheck.notify;

/**
 * A delivery failure whose message is safe to log: it must never contain a URL, a header value or a
 * password.
 */
public class NotificationException extends Exception {

    public NotificationException(String message) {
        super(message);
    }
}
