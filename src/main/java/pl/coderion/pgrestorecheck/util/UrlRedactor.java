package pl.coderion.pgrestorecheck.util;

import java.net.URI;

/**
 * Strips everything that may carry secrets (query string, fragment, user info) from URLs before
 * logging.
 */
public final class UrlRedactor {

    private UrlRedactor() {}

    public static String redact(URI uri) {
        if (uri == null) {
            return "<none>";
        }
        StringBuilder sb = new StringBuilder();
        if (uri.getScheme() != null) {
            sb.append(uri.getScheme()).append("://");
        }
        if (uri.getHost() != null) {
            sb.append(uri.getHost());
        }
        if (uri.getPort() > 0) {
            sb.append(':').append(uri.getPort());
        }
        if (uri.getRawPath() != null) {
            sb.append(uri.getRawPath());
        }
        if (uri.getRawQuery() != null) {
            sb.append("?<redacted>");
        }
        return sb.toString();
    }

    public static String redact(String url) {
        try {
            return redact(URI.create(url));
        } catch (IllegalArgumentException e) {
            return "<invalid url>";
        }
    }
}
