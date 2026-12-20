package pl.coderion.pgrestorecheck.util;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.stream.Stream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Helpers for owner-only temporary directories that are always cleaned up. */
public final class TempFiles {

    public static final String PREFIX = "pgrc-";
    private static final Logger log = LoggerFactory.getLogger(TempFiles.class);

    private TempFiles() {}

    /**
     * Creates a fresh directory under {@code base} readable only by the current user (where
     * supported).
     */
    public static Path createPrivateDir(Path base) throws IOException {
        Files.createDirectories(base);
        try {
            return Files.createTempDirectory(
                    base,
                    PREFIX,
                    PosixFilePermissions.asFileAttribute(
                            PosixFilePermissions.fromString("rwx------")));
        } catch (UnsupportedOperationException e) {
            return Files.createTempDirectory(base, PREFIX);
        }
    }

    public static void restrictToOwner(Path file) {
        try {
            Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"));
        } catch (UnsupportedOperationException | IOException e) {
            // not a POSIX file system (Windows); the private parent directory still applies
        }
    }

    public static void deleteQuietly(Path root) {
        if (root == null || !Files.exists(root)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(root)) {
            walk.sorted(Comparator.reverseOrder())
                    .forEach(p -> {
                        try {
                            Files.deleteIfExists(p);
                        } catch (IOException e) {
                            log.warn("Could not delete temporary path {}: {}", p, e.getMessage());
                        }
                    });
        } catch (IOException | UncheckedIOException e) {
            log.warn("Could not clean up {}: {}", root, e.getMessage());
        }
    }

    /** Removes {@code pgrc-*} directories left behind by an interrupted run. */
    public static int purgeStale(Path base, Duration olderThan) {
        if (!Files.isDirectory(base)) {
            return 0;
        }
        int removed = 0;
        Instant cutoff = Instant.now().minus(olderThan);
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(base, PREFIX + "*")) {
            for (Path dir : ds) {
                FileTime mtime = Files.getLastModifiedTime(dir);
                if (Files.isDirectory(dir) && mtime.toInstant().isBefore(cutoff)) {
                    deleteQuietly(dir);
                    removed++;
                }
            }
        } catch (IOException e) {
            log.warn("Could not scan {} for stale temporary directories: {}", base, e.getMessage());
        }
        return removed;
    }
}
