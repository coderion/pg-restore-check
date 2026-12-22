package pl.coderion.pgrestorecheck.report;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The naming convention of the report directory ({@code report-<timestamp>-<run id>.json} with an
 * {@code .html} twin) and the operations that depend on it: listing and retention. {@code latest.*}
 * and {@code history.json} are never touched here.
 */
public final class ReportFiles {

    private static final Logger log = LoggerFactory.getLogger(ReportFiles.class);

    /** The id of a report is its file name without the extension. */
    private static final Pattern ID = Pattern.compile("report-\\d{8}T\\d{6}Z-[A-Za-z0-9-]{1,64}");

    private ReportFiles() {}

    /** Whether {@code id} has the shape of a report id (guards every lookup by user input). */
    public static boolean isValidId(String id) {
        return id != null && ID.matcher(id).matches();
    }

    /** Report ids found in {@code dir}, newest first (the timestamp sorts lexicographically). */
    public static List<String> ids(Path dir) {
        List<String> ids = new ArrayList<>();
        if (!Files.isDirectory(dir)) {
            return ids;
        }
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(dir, "report-*.json")) {
            for (Path p : ds) {
                String name = p.getFileName().toString();
                String id = name.substring(0, name.length() - ".json".length());
                if (isValidId(id) && Files.isRegularFile(p)) {
                    ids.add(id);
                }
            }
        } catch (IOException e) {
            log.warn("Could not list the reports in {}: {}", dir, e.getMessage());
        }
        ids.sort(Comparator.reverseOrder());
        return ids;
    }

    /**
     * Deletes the oldest reports (JSON and HTML) so that at most {@code keep} remain.
     *
     * @param keep how many of the newest reports to keep; {@code 0} or less keeps everything
     * @return the number of reports deleted
     */
    public static int prune(Path dir, int keep) {
        if (keep <= 0) {
            return 0;
        }
        List<String> ids = ids(dir);
        int deleted = 0;
        for (int i = keep; i < ids.size(); i++) {
            String id = ids.get(i);
            try {
                Files.deleteIfExists(dir.resolve(id + ".html"));
                Files.deleteIfExists(dir.resolve(id + ".json"));
                deleted++;
            } catch (IOException e) {
                log.warn("Could not delete the old report {}: {}", id, e.getMessage());
            }
        }
        if (deleted > 0) {
            log.info("Retention: deleted {} old report(s), keeping the newest {}", deleted, keep);
        }
        return deleted;
    }
}
