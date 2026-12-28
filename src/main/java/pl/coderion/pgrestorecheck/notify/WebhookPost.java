package pl.coderion.pgrestorecheck.notify;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** POSTs a JSON document. The URL and the headers are secrets and are never logged. */
final class WebhookPost {

    private static final Logger log = LoggerFactory.getLogger(WebhookPost.class);

    private final HttpClient client =
            HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private final Duration timeout;

    WebhookPost() {
        this(Duration.ofSeconds(15));
    }

    /**
     * @param timeout for the whole exchange, the body of the answer included
     */
    WebhookPost(Duration timeout) {
        this.timeout = timeout;
    }

    void send(String name, String url, String authorization, String json)
            throws NotificationException, InterruptedException {
        HttpRequest.Builder request;
        try {
            request = HttpRequest.newBuilder(URI.create(url));
        } catch (IllegalArgumentException e) {
            // the message of the exception contains the URL
            throw new NotificationException("the URL is not a valid http(s) address");
        }
        request.header("Content-Type", "application/json; charset=UTF-8")
                .POST(HttpRequest.BodyPublishers.ofString(json));
        if (authorization != null) {
            try {
                request.header("Authorization", authorization);
            } catch (IllegalArgumentException e) {
                throw new NotificationException(
                        "the Authorization value contains characters a header cannot hold");
            }
        }
        // the timeout of HttpRequest ends with the response headers; a stalled body needs this one
        CompletableFuture<HttpResponse<Void>> call =
                client.sendAsync(request.build(), HttpResponse.BodyHandlers.discarding());
        HttpResponse<Void> response;
        try {
            response = call.get(timeout.toNanos(), TimeUnit.NANOSECONDS);
        } catch (TimeoutException e) {
            call.cancel(true);
            throw new NotificationException("no complete answer within " + timeout);
        } catch (ExecutionException e) {
            String reason = e.getCause().getClass().getSimpleName();
            throw new NotificationException(
                    e.getCause() instanceof IOException
                            ? "could not send the request (" + reason + ")"
                            : reason);
        }
        if (response.statusCode() / 100 != 2) {
            log.error("{} webhook answered HTTP {}", name, response.statusCode());
        }
    }
}
