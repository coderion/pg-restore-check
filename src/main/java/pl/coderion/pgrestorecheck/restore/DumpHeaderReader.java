package pl.coderion.pgrestorecheck.restore;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import pl.coderion.pgrestorecheck.restore.DumpInfo.Format;

/**
 * Reads the header of a dump to detect its format and the PostgreSQL version that produced it. Done
 * in Java so that the version is known even when the (older) {@code pg_restore} in the target
 * container rejects the archive.
 */
public final class DumpHeaderReader {

    private static final int WINDOW = 64 * 1024;
    private static final Pattern DUMPED_FROM =
            Pattern.compile("^-- Dumped from database version (.+)$", Pattern.MULTILINE);
    private static final Pattern DUMPED_BY =
            Pattern.compile("^-- Dumped by pg_dump version (.+)$", Pattern.MULTILINE);
    private static final Pattern MAJOR = Pattern.compile("^(\\d+)(?:\\.(\\d+))?");

    private DumpHeaderReader() {}

    public static DumpInfo read(Path file) throws IOException {
        byte[] head;
        try (InputStream in = Files.newInputStream(file)) {
            head = in.readNBytes(WINDOW);
        }
        if (startsWith(head, "PGDMP")) {
            return readCustom(head);
        }
        if (head.length > 262
                && new String(head, 257, 5, StandardCharsets.ISO_8859_1).equals("ustar")) {
            return new DumpInfo(Format.TAR, null, null, null);
        }
        if (head.length > 2 && (head[0] & 0xff) == 0x1f && (head[1] & 0xff) == 0x8b) {
            return new DumpInfo(Format.GZIP, null, null, null);
        }
        if (looksLikeText(head)) {
            String text = new String(head, StandardCharsets.UTF_8);
            Matcher from = DUMPED_FROM.matcher(text);
            Matcher by = DUMPED_BY.matcher(text);
            String version = from.find() ? from.group(1).trim() : null;
            return new DumpInfo(
                    Format.PLAIN, majorOf(version), version, by.find() ? by.group(1).trim() : null);
        }
        return DumpInfo.unknown();
    }

    private static DumpInfo readCustom(byte[] b) {
        try {
            Cursor c = new Cursor(b, 5);
            int vmaj = c.u8();
            int vmin = c.u8();
            c.u8(); // revision
            c.intSize = c.u8();
            c.u8(); // offset size
            c.u8(); // format
            if (vmaj > 1 || (vmaj == 1 && vmin >= 15)) {
                c.u8(); // compression algorithm
            } else {
                c.readInt(); // compression level
            }
            for (int i = 0; i < 7; i++) {
                c.readInt(); // creation time (sec, min, hour, mday, mon, year, isdst)
            }
            c.readString(); // database name
            String server = c.readString();
            String dump = c.readString();
            return new DumpInfo(Format.CUSTOM, majorOf(server), server, dump);
        } catch (RuntimeException e) {
            return new DumpInfo(Format.CUSTOM, null, null, null);
        }
    }

    static Integer majorOf(String version) {
        if (version == null) {
            return null;
        }
        Matcher m = MAJOR.matcher(version.trim());
        return m.find() ? Integer.valueOf(m.group(1)) : null;
    }

    private static boolean startsWith(byte[] b, String prefix) {
        byte[] p = prefix.getBytes(StandardCharsets.US_ASCII);
        if (b.length < p.length) {
            return false;
        }
        for (int i = 0; i < p.length; i++) {
            if (b[i] != p[i]) {
                return false;
            }
        }
        return true;
    }

    private static boolean looksLikeText(byte[] b) {
        int n = Math.min(b.length, 4096);
        if (n == 0) {
            return false;
        }
        for (int i = 0; i < n; i++) {
            if (b[i] == 0) {
                return false;
            }
        }
        return true;
    }

    /**
     * pg_dump archive primitives: ints are a sign byte followed by {@code intSize} little-endian
     * bytes.
     */
    private static final class Cursor {
        private final byte[] b;
        private int pos;
        private int intSize = 4;

        Cursor(byte[] b, int pos) {
            this.b = b;
            this.pos = pos;
        }

        int u8() {
            return b[pos++] & 0xff;
        }

        int readInt() {
            boolean negative = u8() != 0;
            int value = 0;
            for (int i = 0; i < intSize; i++) {
                value |= u8() << (8 * i);
            }
            return negative ? -value : value;
        }

        String readString() {
            int len = readInt();
            if (len < 0) {
                return null;
            }
            String s = new String(b, pos, len, StandardCharsets.UTF_8);
            pos += len;
            return s;
        }
    }
}
