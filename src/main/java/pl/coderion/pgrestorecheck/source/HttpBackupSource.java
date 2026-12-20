package pl.coderion.pgrestorecheck.source;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.URLDecoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import pl.coderion.pgrestorecheck.config.RestoreCheckProperties.Source;
import pl.coderion.pgrestorecheck.util.TempFiles;
import pl.coderion.pgrestorecheck.util.UrlRedactor;

/**
 * Downloads a backup from a single URL (optionally with a {@code {date}} placeholder).
 *
 * <ul>
 *   <li>HTTPS is mandatory unless {@code allow-insecure-http} is set; certificates are always
 *       verified.
 *   <li>The body is streamed to an owner-only temporary file; size and total time are limited.
 *   <li>Interrupted downloads are resumed with {@code Range} when the server advertises support.
 *   <li>Redirects are followed manually: HTTPS is enforced on every hop and the auth header is
 *       dropped when the host changes. Tokens and query strings (presigned signatures) are never
 *       logged.
 * </ul>
 */
public final class HttpBackupSource implements BackupSource {

    private static final Logger log = LoggerFactory.getLogger(HttpBackupSource.class);
    private static final ExecutorService COPY_POOL =
            Executors.newCachedThreadPool(r -> {
                Thread t = new Thread(r, "pgrc-download");
                t.setDaemon(true);
                return t;
            });
    private static final Pattern URL_IN_TEXT = Pattern.compile("https?://\\S+");
    private static final int MAX_REDIRECTS = 5;

    private final Source cfg;
    private final Path workDir;
    private final Clock clock;
    private final Function<String, String> env;
    private final HttpClient client;

    public HttpBackupSource(Source cfg, Path workDir) {
        this(cfg, workDir, Clock.systemUTC(), System::getenv);
    }

    HttpBackupSource(Source cfg, Path workDir, Clock clock, Function<String, String> env) {
        this.cfg = cfg;
        this.workDir = workDir;
        this.clock = clock;
        this.env = env;
        this.client =
                HttpClient.newBuilder()
                        .connectTimeout(cfg.connectTimeout())
                        .followRedirects(HttpClient.Redirect.NEVER)
                        .build();
    }

    @Override
    public String type() {
        return "http";
    }

    @Override
    public BackupHandle fetch() {
        List<URI> candidates = candidates();
        Path dir = null;
        try {
            dir = TempFiles.createPrivateDir(workDir);
            Path file = dir.resolve("backup.dump");
            NotFoundException notFound = null;
            for (URI uri : candidates) {
                requireSecure(uri);
                log.info("Downloading backup from {}", UrlRedactor.redact(uri));
                try {
                    Download d = download(uri, file);
                    TempFiles.restrictToOwner(file);
                    String name = fileName(uri);
                    Instant modified =
                            d.lastModified() != null ? d.lastModified() : dateFromName(name);
                    String expected =
                            ChecksumVerifier.resolveExpected(
                                    cfg, sidecar(uri), authHeadersFor(uri));
                    return new BackupHandle(
                            file, new BackupMetadata(name, d.size(), modified, expected), dir);
                } catch (NotFoundException e) {
                    notFound = e;
                }
            }
            throw notFound != null
                    ? notFound
                    : new BackupSourceException("No download URL candidates");
        } catch (IOException e) {
            TempFiles.deleteQuietly(dir);
            throw new BackupSourceException(
                    "Cannot prepare temporary storage: " + e.getMessage(), e);
        } catch (RuntimeException e) {
            TempFiles.deleteQuietly(dir);
            throw e;
        }
    }

    // ---- URL handling -------------------------------------------------------------------------

    private List<URI> candidates() {
        String url = cfg.url();
        if (!url.contains("{date}")) {
            return List.of(URI.create(url));
        }
        DateTimeFormatter fmt = DateTimeFormatter.ofPattern(cfg.dateFormat());
        List<URI> out = new ArrayList<>();
        LocalDate today = LocalDate.now(clock.withZone(ZoneOffset.UTC));
        for (int i = 0; i <= cfg.dateLookbackDays(); i++) {
            out.add(URI.create(url.replace("{date}", today.minusDays(i).format(fmt))));
        }
        return out;
    }

    private void requireSecure(URI uri) {
        if (!"https".equalsIgnoreCase(uri.getScheme()) && !cfg.allowInsecureHttp()) {
            throw new BackupSourceException(
                    "HTTPS is required for "
                            + UrlRedactor.redact(uri)
                            + " (set source.allow-insecure-http: true to override, not recommended)");
        }
    }

    private Map<String, String> authHeaders() {
        if (cfg.auth() == null) {
            return Map.of();
        }
        String value = env.apply(cfg.auth().valueFromEnv());
        if (value == null || value.isBlank()) {
            throw new BackupSourceException(
                    "Environment variable "
                            + cfg.auth().valueFromEnv()
                            + " (source.auth.value-from-env) is not set");
        }
        return Map.of(cfg.auth().header(), value);
    }

    /** Auth headers are only sent to the host the backup URL points to. */
    private Map<String, String> authHeadersFor(URI target) {
        URI base = URI.create(cfg.url().replace("{date}", "x"));
        if (sameOrigin(base, target)) {
            return authHeaders();
        }
        return Map.of();
    }

    private static boolean sameOrigin(URI a, URI b) {
        return a.getHost() != null
                && a.getHost().equalsIgnoreCase(b.getHost())
                && String.valueOf(a.getScheme()).equalsIgnoreCase(String.valueOf(b.getScheme()))
                && effectivePort(a) == effectivePort(b);
    }

    private static int effectivePort(URI u) {
        return u.getPort() > 0 ? u.getPort() : "https".equalsIgnoreCase(u.getScheme()) ? 443 : 80;
    }

    private ChecksumVerifier.SidecarReader sidecar(URI uri) {
        return suffix -> {
            if (uri.getRawQuery() != null) {
                throw new BackupSourceException(
                        "source.checksum-suffix cannot be used with URLs that have a query string; use checksum-url");
            }
            return HttpTextFetcher.get(
                    URI.create(uri + suffix),
                    authHeadersFor(uri),
                    cfg.allowInsecureHttp(),
                    cfg.connectTimeout(),
                    cfg.responseTimeout());
        };
    }

    private static String fileName(URI uri) {
        String path = uri.getPath() == null ? "" : uri.getPath();
        String name = path.substring(path.lastIndexOf('/') + 1);
        return name.isBlank() ? "backup" : URLDecoder.decode(name, StandardCharsets.UTF_8);
    }

    private Instant dateFromName(String name) {
        Matcher m = Pattern.compile(cfg.filenameDateRegex()).matcher(name);
        if (!m.find()) {
            return null;
        }
        String text = m.groupCount() >= 1 ? m.group(1) : m.group();
        try {
            return LocalDate.parse(text, DateTimeFormatter.ofPattern(cfg.dateFormat()))
                    .atStartOfDay(ZoneOffset.UTC)
                    .toInstant();
        } catch (DateTimeParseException e) {
            try {
                return LocalDate.parse(text).atStartOfDay(ZoneOffset.UTC).toInstant();
            } catch (DateTimeParseException e2) {
                return null;
            }
        }
    }

    // ---- download with resume -------------------------------------------------------------------

    private record Download(long size, Instant lastModified) {}

    private static final class NotFoundException extends BackupSourceException {
        NotFoundException(String message) {
            super(message);
        }
    }

    private Download download(URI uri, Path file) {
        AtomicLong written = new AtomicLong();
        boolean ranges = false;
        String validator = null;
        Long total = null;
        Instant lastModified = null;
        long maxSize = cfg.maxSize().toBytes();
        long deadlineNanos = System.nanoTime() + cfg.downloadTimeout().toNanos();
        int attempt = 0;

        while (true) {
            try {
                HttpResponse<InputStream> resp = send(uri, ranges ? written.get() : 0, validator);
                int status = resp.statusCode();
                try (InputStream body = resp.body()) {
                    boolean append;
                    if (status == 401 || status == 403) {
                        throw new BackupSourceException(
                                "Server denied access (HTTP "
                                        + status
                                        + ") for "
                                        + UrlRedactor.redact(uri)
                                        + "; check the credentials");
                    } else if (status == 404) {
                        throw new NotFoundException(
                                "Backup not found (HTTP 404) at " + UrlRedactor.redact(uri));
                    } else if (status == 206
                            && written.get() > 0
                            && contentRangeStart(resp) == written.get()) {
                        append = true;
                    } else if (status == 200 || status == 206) {
                        if (status == 206) {
                            throw new IOException("server returned an unexpected byte range");
                        }
                        written.set(0);
                        append = false;
                        total =
                                resp.headers().firstValueAsLong("Content-Length").stream()
                                        .boxed()
                                        .findFirst()
                                        .orElse(null);
                        if (total != null && total > maxSize) {
                            throw new BackupSourceException(
                                    "Backup size "
                                            + total
                                            + " bytes exceeds source.max-size ("
                                            + maxSize
                                            + " bytes)");
                        }
                        lastModified =
                                resp.headers()
                                        .firstValue("Last-Modified")
                                        .map(HttpBackupSource::parseHttpDate)
                                        .orElse(null);
                        String etag = resp.headers().firstValue("ETag").orElse(null);
                        validator =
                                etag != null && !etag.startsWith("W/")
                                        ? etag
                                        : resp.headers().firstValue("Last-Modified").orElse(null);
                        ranges =
                                resp.headers()
                                        .firstValue("Accept-Ranges")
                                        .map(v -> v.equalsIgnoreCase("bytes"))
                                        .orElse(false);
                    } else if (status >= 500) {
                        throw new IOException("server error HTTP " + status);
                    } else {
                        throw new BackupSourceException(
                                "Unexpected HTTP status "
                                        + status
                                        + " from "
                                        + UrlRedactor.redact(uri));
                    }
                    copy(body, file, append, written, maxSize, deadlineNanos);
                }
                if (total != null && written.get() != total) {
                    throw new IOException(
                            "incomplete download (" + written.get() + " of " + total + " bytes)");
                }
                return new Download(written.get(), lastModified);
            } catch (IOException e) {
                attempt++;
                if (attempt > cfg.maxRetries() || System.nanoTime() > deadlineNanos) {
                    throw new BackupSourceException(
                            "Download from "
                                    + UrlRedactor.redact(uri)
                                    + " failed after "
                                    + attempt
                                    + " attempt(s): "
                                    + describe(e),
                            e);
                }
                log.warn(
                        "Download interrupted after {} bytes ({}); retrying{}",
                        written.get(),
                        describe(e),
                        ranges && written.get() > 0 ? " with Range" : " from scratch");
                sleep(200L * attempt);
            }
        }
    }

    private HttpResponse<InputStream> send(URI start, long rangeFrom, String validator)
            throws IOException {
        URI current = start;
        for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
            requireSecure(current);
            HttpRequest.Builder rb =
                    HttpRequest.newBuilder(current)
                            .timeout(cfg.responseTimeout())
                            .header("User-Agent", "pg-restore-check")
                            .GET();
            authHeadersFor(current).forEach(rb::header);
            if (rangeFrom > 0) {
                rb.header("Range", "bytes=" + rangeFrom + "-");
                if (validator != null) {
                    rb.header("If-Range", validator);
                }
            }
            HttpResponse<InputStream> resp;
            try {
                resp = client.send(rb.build(), HttpResponse.BodyHandlers.ofInputStream());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new BackupSourceException("Interrupted while downloading the backup", e);
            }
            int sc = resp.statusCode();
            if ((sc == 301 || sc == 302 || sc == 303 || sc == 307 || sc == 308)
                    && resp.headers().firstValue("Location").isPresent()) {
                resp.body().close();
                current = current.resolve(resp.headers().firstValue("Location").get());
                continue;
            }
            return resp;
        }
        throw new BackupSourceException("Too many redirects from " + UrlRedactor.redact(start));
    }

    private static long contentRangeStart(HttpResponse<?> resp) {
        // Content-Range: bytes 400-999/1000
        return resp.headers()
                .firstValue("Content-Range")
                .map(v -> {
                    Matcher m = Pattern.compile("bytes (\\d+)-").matcher(v);
                    return m.find() ? Long.parseLong(m.group(1)) : -1L;
                })
                .orElse(-1L);
    }

    private static void copy(
            InputStream in,
            Path file,
            boolean append,
            AtomicLong written,
            long maxSize,
            long deadlineNanos)
            throws IOException {
        Future<?> task =
                COPY_POOL.submit(() -> {
                    StandardOpenOption mode =
                            append
                                    ? StandardOpenOption.APPEND
                                    : StandardOpenOption.TRUNCATE_EXISTING;
                    try (OutputStream out =
                            Files.newOutputStream(
                                    file,
                                    StandardOpenOption.CREATE,
                                    StandardOpenOption.WRITE,
                                    mode)) {
                        byte[] buf = new byte[1 << 16];
                        int n;
                        while ((n = in.read(buf)) > 0) {
                            out.write(buf, 0, n);
                            if (written.addAndGet(n) > maxSize) {
                                throw new BackupSourceException(
                                        "Download exceeded source.max-size ("
                                                + maxSize
                                                + " bytes)");
                            }
                        }
                    }
                    return null;
                });
        try {
            task.get(Math.max(1, deadlineNanos - System.nanoTime()), TimeUnit.NANOSECONDS);
        } catch (TimeoutException e) {
            task.cancel(true);
            try {
                in.close();
            } catch (IOException ignored) {
                // closing only unblocks the reader
            }
            throw new BackupSourceException("Download exceeded source.download-timeout");
        } catch (InterruptedException e) {
            task.cancel(true);
            Thread.currentThread().interrupt();
            throw new BackupSourceException("Interrupted while downloading the backup", e);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof IOException io) {
                throw io;
            }
            if (cause instanceof BackupSourceException bse) {
                throw bse;
            }
            throw new IOException(cause);
        }
    }

    private static Instant parseHttpDate(String value) {
        try {
            return ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant();
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    private static String describe(IOException e) {
        String msg = e.getMessage() == null ? "" : e.getMessage();
        Matcher m = URL_IN_TEXT.matcher(msg);
        msg = m.replaceAll(r -> Matcher.quoteReplacement(UrlRedactor.redact(r.group())));
        return e.getClass().getSimpleName() + (msg.isBlank() ? "" : ": " + msg);
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
