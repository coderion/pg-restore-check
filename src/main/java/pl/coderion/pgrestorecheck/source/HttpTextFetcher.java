package pl.coderion.pgrestorecheck.source;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;

import pl.coderion.pgrestorecheck.util.UrlRedactor;

/** Fetches a small text document (checksum file) over HTTP(S) without following redirects. */
final class HttpTextFetcher {

    private static final int MAX_BYTES = 64 * 1024;

    private HttpTextFetcher() {}

    static String get(
            URI uri,
            Map<String, String> headers,
            boolean allowInsecure,
            Duration connectTimeout,
            Duration responseTimeout)
            throws IOException, InterruptedException {
        if (!"https".equalsIgnoreCase(uri.getScheme()) && !allowInsecure) {
            throw new BackupSourceException(
                    "HTTPS is required for "
                            + UrlRedactor.redact(uri)
                            + " (set source.allow-insecure-http to override)");
        }
        HttpClient client =
                HttpClient.newBuilder()
                        .connectTimeout(connectTimeout)
                        .followRedirects(HttpClient.Redirect.NEVER)
                        .build();
        HttpRequest.Builder rb = HttpRequest.newBuilder(uri).timeout(responseTimeout).GET();
        headers.forEach(rb::header);
        HttpResponse<byte[]> resp =
                client.send(rb.build(), HttpResponse.BodyHandlers.ofByteArray());
        if (resp.statusCode() != 200) {
            throw new BackupSourceException(
                    "Checksum request to "
                            + UrlRedactor.redact(uri)
                            + " failed with HTTP "
                            + resp.statusCode());
        }
        if (resp.body().length > MAX_BYTES) {
            throw new BackupSourceException("Checksum document is unexpectedly large");
        }
        return new String(resp.body(), java.nio.charset.StandardCharsets.UTF_8);
    }
}
