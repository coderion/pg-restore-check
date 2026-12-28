package pl.coderion.pgrestorecheck.restore;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Arrays;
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
    private static final int SCAN = 1024 * 1024;
    private static final int OVERLAP = 256; // several times longer than a marker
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
        boolean clusterEnd = false;
        while (last.find()) {
            complete = last.group(2) != null;
            clusterEnd = last.group(1) != null;
        }
        boolean clusterEndMissing = false;
        if (complete && cluster && !clusterEnd) {
            // Either a cluster dump that was cut off after one of its databases, or a complete
            // "pg_dumpall --globals-only" followed by a pg_dump in the same file.
            clusterEndMissing = !everyClusterDumpEnds(file);
        }
        return complete && !clusterEndMissing
                ? null
                : "the SQL file does not end with \"-- PostgreSQL database "
                        + (clusterEndMissing ? "cluster " : "")
                        + "dump complete\", so it was cut off";
    }

    /** Reads the whole file, so it is only used when its first and last marker do not match. */
    private static boolean everyClusterDumpEnds(Path file) throws IOException {
        int open = 0;
        try (RandomAccessFile in = new RandomAccessFile(file.toFile(), "r")) {
            long size = in.length();
            long next = 0; // where the search continues: everything before it has been judged
            for (long offset = 0; offset < size; offset += SCAN - OVERLAP) {
                byte[] chunk = read(in, offset, SCAN);
                boolean atEnd = offset + chunk.length >= size;
                Matcher marker = MARKER.matcher(text(chunk));
                while (marker.find()) {
                    boolean cutByChunk =
                            (marker.start() == 0 && offset > 0)
                                    || (!atEnd && marker.start() >= chunk.length - OVERLAP / 2);
                    if (cutByChunk || offset + marker.start() < next) {
                        continue; // seen whole in the previous or the next chunk
                    }
                    next = offset + marker.end();
                    if (marker.group(1) != null) {
                        open += marker.group(2) == null ? 1 : -1;
                    }
                }
                if (atEnd) {
                    break;
                }
            }
        }
        return open <= 0;
    }

    /**
     * Follows the headers of the archive: every member has to fit into the file, and a block of
     * zeros has to follow the last one (pg_dump writes two, very old versions one).
     */
    private static String checkTar(Path file) throws IOException {
        try (RandomAccessFile in = new RandomAccessFile(file.toFile(), "r")) {
            long offset = 0;
            while (offset + TAR_BLOCK <= in.length()) {
                byte[] header = read(in, offset, TAR_BLOCK);
                if (isZero(header)) {
                    return null;
                }
                long size = tarMemberSize(header);
                if (size < 0) {
                    return "the tar archive is damaged at byte " + offset;
                }
                long blocks = size / TAR_BLOCK + (size % TAR_BLOCK == 0 ? 0 : 1);
                if (blocks > in.length() / TAR_BLOCK) {
                    break;
                }
                offset += TAR_BLOCK + blocks * TAR_BLOCK;
            }
            return "the tar archive ends before its end marker, so it was cut off";
        }
    }

    private static boolean isZero(byte[] bytes) {
        for (byte b : bytes) {
            if (b != 0) {
                return false;
            }
        }
        return true;
    }

    /**
     * @return the size in bytes, or -1 if this is not a tar header
     */
    private static long tarMemberSize(byte[] header) {
        if (!text(Arrays.copyOfRange(header, 257, 262)).equals("ustar")) {
            return -1;
        }
        if ((header[124] & 0x80) != 0) { // binary, for members of 8 GB and more
            long size = 0;
            for (int i = 128; i < 136; i++) {
                size = (size << 8) | (header[i] & 0xff);
            }
            return size;
        }
        try {
            return Long.parseLong(text(Arrays.copyOfRange(header, 124, 136)).trim(), 8);
        } catch (NumberFormatException e) {
            return -1;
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
