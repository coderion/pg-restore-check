package pl.coderion.pgrestorecheck.restore;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;

import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Which files of a WAL archive recovery can need. Everything written before the base backup started
 * is left out; the backup itself says where it started ({@code backup_label}). When that cannot be
 * read, every file is kept.
 */
final class WalSelection {

    private static final Logger log = LoggerFactory.getLogger(WalSelection.class);

    // pg_basebackup writes backup_label at the beginning of the archive
    private static final int ENTRIES_TO_SEARCH = 16;
    private static final Pattern START =
            Pattern.compile("^START WAL LOCATION: .*\\(file [0-9A-F]{8}([0-9A-F]{16})\\)");
    private static final Pattern SEGMENT = Pattern.compile("^[0-9A-F]{8}([0-9A-F]{16})(\\..*)?$");

    private WalSelection() {}

    static Predicate<String> neededFor(Path baseBackup) {
        try (InputStream raw = new BufferedInputStream(Files.newInputStream(baseBackup))) {
            raw.mark(2);
            boolean gzip = raw.read() == 0x1f && raw.read() == 0x8b;
            raw.reset();
            try (var tar = new TarArchiveInputStream(gzip ? new GZIPInputStream(raw) : raw)) {
                TarArchiveEntry entry;
                for (int i = 0; i < ENTRIES_TO_SEARCH; i++) {
                    entry = tar.getNextEntry();
                    if (entry == null) {
                        break;
                    }
                    if (entry.getName().equals("backup_label")) {
                        String label = new String(tar.readNBytes(4096), StandardCharsets.UTF_8);
                        Matcher m = START.matcher(label);
                        if (m.find()) {
                            return from(m.group(1));
                        }
                        break;
                    }
                }
            }
        } catch (IOException e) {
            // the restore itself will report a damaged backup
            log.debug("Could not read backup_label: {}", e.getMessage());
        }
        log.warn("No start position found in the base backup; copying the whole WAL archive");
        return name -> true;
    }

    /**
     * Keeps segments at or after {@code start} on any timeline, and every other file (timeline
     * history files among them).
     */
    private static Predicate<String> from(String start) {
        return name -> {
            Matcher m = SEGMENT.matcher(name);
            return !m.matches() || m.group(1).compareTo(start) >= 0;
        };
    }
}
