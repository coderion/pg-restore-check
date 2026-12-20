package pl.coderion.pgrestorecheck.source;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.regex.Pattern;

import pl.coderion.pgrestorecheck.config.RestoreCheckProperties.Source;

/**
 * SHA-256 computation and parsing of expected checksums (plain hex, {@code sha256sum} output,
 * {@code sha256:hex}).
 */
public final class ChecksumVerifier {

    private static final Pattern HEX64 = Pattern.compile("[0-9a-fA-F]{64}");

    private ChecksumVerifier() {}

    /** Reads the sidecar text (e.g. a {@code .sha256} file) that belongs to the backup. */
    @FunctionalInterface
    public interface SidecarReader {
        String read(String suffix) throws Exception;
    }

    public static String sha256(Path file) throws IOException {
        try (InputStream in = Files.newInputStream(file)) {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[1 << 16];
            int n;
            while ((n = in.read(buf)) > 0) {
                md.update(buf, 0, n);
            }
            return HexFormat.of().formatHex(md.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Extracts a SHA-256 from text like {@code <hex> file.dump}, {@code SHA256 (file) = <hex>} or
     * {@code sha256:<hex>}.
     *
     * @throws BackupSourceException if no 64 character hex digest is found
     */
    public static String parseExpected(String text) {
        if (text != null) {
            var m = Pattern.compile("(?<![0-9a-fA-F])[0-9a-fA-F]{64}(?![0-9a-fA-F])").matcher(text);
            if (m.find()) {
                return m.group().toLowerCase();
            }
        }
        throw new BackupSourceException(
                "Configured checksum does not contain a SHA-256 value (64 hex characters)");
    }

    /**
     * Resolves the expected checksum for a source from {@code checksum} (value), {@code
     * checksum-url} or {@code checksum-suffix} (sidecar next to the backup), in this order. Returns
     * {@code null} if none is set.
     */
    public static String resolveExpected(
            Source cfg, SidecarReader sidecar, Map<String, String> urlHeaders) {
        try {
            if (cfg.checksum() != null && !cfg.checksum().isBlank()) {
                return parseExpected(cfg.checksum());
            }
            if (cfg.checksumUrl() != null && !cfg.checksumUrl().isBlank()) {
                return parseExpected(
                        HttpTextFetcher.get(
                                URI.create(cfg.checksumUrl()),
                                urlHeaders,
                                cfg.allowInsecureHttp(),
                                cfg.connectTimeout(),
                                cfg.responseTimeout()));
            }
            if (cfg.checksumSuffix() != null
                    && !cfg.checksumSuffix().isBlank()
                    && sidecar != null) {
                return parseExpected(sidecar.read(cfg.checksumSuffix()));
            }
            return null;
        } catch (BackupSourceException e) {
            throw e;
        } catch (Exception e) {
            throw new BackupSourceException(
                    "Could not obtain the expected checksum: " + e.getMessage(), e);
        }
    }
}
