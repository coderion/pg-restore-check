package pl.coderion.pgrestorecheck.restore;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import pl.coderion.pgrestorecheck.restore.DumpInfo.Format;

/**
 * Finds dumps that were cut off, for example by a full disk, in the formats where the restore does
 * not notice it: {@code psql} takes the end of a plain SQL file for the end of the data, and {@code
 * pg_restore} may silently skip the missing part of a tar archive or never finish. (For custom
 * format archives {@code pg_restore} reports the missing data itself.)
 */
public final class DumpCompleteness {

    private static final int WINDOW = 64 * 1024;
    private static final int TAR_BLOCK = 512;

    /** The first and the last comment written by pg_dump, pg_dumpall and {@code pg_restore -f}. */
    private static final Pattern MARKER =
            Pattern.compile(
                    "^-- PostgreSQL database (cluster )?dump( complete)?\\r?$", Pattern.MULTILINE);

    private DumpCompleteness() {}

    /**
     * @return why the dump is incomplete, or {@code null} if nothing is wrong or it cannot be told
     *     (such as SQL that was not written by pg_dump)
     */
    public static String findTruncation(Path file, Format format) throws IOException {
        return switch (format) {
            case PLAIN -> checkPlain(file);
            case TAR -> checkTar(file);
            default -> null;
        };
    }

    private static String checkPlain(Path file) throws IOException {
        Matcher first;
        Matcher last;
        try (RandomAccessFile in = new RandomAccessFile(file.toFile(), "r")) {
            first = MARKER.matcher(text(read(in, 0, WINDOW)));
            last = MARKER.matcher(text(read(in, Math.max(0, in.length() - WINDOW), WINDOW)));
        }
        if (!first.find()) {
            return null; // not written by pg_dump, or its comments were removed
        }
        boolean cluster = first.group(1) != null;
        boolean complete = false;
        while (last.find()) {
            // a cluster dump contains complete dumps of single databases
            complete = last.group(2) != null && (!cluster || last.group(1) != null);
        }
        return complete
                ? null
                : "the SQL file does not end with \"-- PostgreSQL database "
                        + (cluster ? "cluster " : "")
                        + "dump complete\", so it was cut off";
    }

    /** A tar archive ends with blocks of zeros (pg_dump writes two, very old versions one). */
    private static String checkTar(Path file) throws IOException {
        try (RandomAccessFile in = new RandomAccessFile(file.toFile(), "r")) {
            long size = in.length();
            if (size % TAR_BLOCK == 0) {
                boolean zeros = true;
                for (byte b : read(in, Math.max(0, size - TAR_BLOCK), TAR_BLOCK)) {
                    zeros &= b == 0;
                }
                if (zeros) {
                    return null;
                }
            }
            return "the tar archive has no end marker, so it was cut off";
        }
    }

    private static byte[] read(RandomAccessFile in, long offset, int max) throws IOException {
        byte[] bytes = new byte[(int) Math.min(max, in.length() - offset)];
        in.seek(offset);
        in.readFully(bytes);
        return bytes;
    }

    /** The markers are ASCII, so any encoding that keeps every byte will do. */
    private static String text(byte[] bytes) {
        return new String(bytes, StandardCharsets.ISO_8859_1);
    }
}
