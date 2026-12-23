package pl.coderion.pgrestorecheck.restore;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.GZIPInputStream;

import pl.coderion.pgrestorecheck.util.TempFiles;

/**
 * A gzip-compressed dump unpacked into a private temporary directory, so that the restore sees an
 * ordinary file. Closing it deletes the unpacked copy; the compressed backup is not touched.
 */
public final class GzipDump implements AutoCloseable {

    private final Path dir;
    private final Path file;

    private GzipDump(Path dir, Path file) {
        this.dir = dir;
        this.file = file;
    }

    /**
     * Unpacks {@code compressed} (possibly made of several gzip members) under {@code workDir}.
     *
     * @throws java.util.zip.ZipException if the data is not valid gzip
     * @throws java.io.EOFException if the data ends too early
     * @throws IOException if reading or writing fails, for example when the disk is full
     */
    public static GzipDump unpack(Path compressed, Path workDir) throws IOException {
        Path dir = TempFiles.createPrivateDir(workDir);
        boolean done = false;
        try {
            Path file = dir.resolve("unpacked.dump");
            try (InputStream in = new GZIPInputStream(Files.newInputStream(compressed), 64 * 1024);
                    OutputStream out = Files.newOutputStream(file)) {
                in.transferTo(out);
            }
            TempFiles.restrictToOwner(file);
            done = true;
            return new GzipDump(dir, file);
        } finally {
            if (!done) {
                TempFiles.deleteQuietly(dir);
            }
        }
    }

    public Path file() {
        return file;
    }

    @Override
    public void close() {
        TempFiles.deleteQuietly(dir);
    }
}
