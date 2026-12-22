package pl.coderion.pgrestorecheck.report;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * Writes {@code report-<timestamp>-<run id>.json} and a human-readable {@code .html} twin, and
 * refreshes {@code latest.json} / {@code latest.html}.
 */
public class ReportWriter {

    private static final Logger log = LoggerFactory.getLogger(ReportWriter.class);
    private static final DateTimeFormatter STAMP =
            DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC);

    private final ObjectMapper mapper =
            JsonMapper.builder().enable(SerializationFeature.INDENT_OUTPUT).build();
    private final Path dir;
    private final int keep;

    public ReportWriter(Path dir) {
        this(dir, 0);
    }

    /**
     * @param keep how many of the newest reports to keep; older ones are deleted after every write.
     *     {@code 0} keeps everything
     */
    public ReportWriter(Path dir, int keep) {
        this.dir = dir;
        this.keep = keep;
    }

    public ObjectMapper mapper() {
        return mapper;
    }

    /**
     * @return the written file, or {@code null} if writing failed (the failure is logged, never
     *     thrown)
     */
    public Path write(RunReport report) {
        try {
            Files.createDirectories(dir);
            String base = "report-" + STAMP.format(report.startedAt()) + "-" + report.runId();
            Path file = dir.resolve(base + ".json");
            mapper.writeValue(file.toFile(), report);
            Files.copy(file, dir.resolve("latest.json"), StandardCopyOption.REPLACE_EXISTING);
            writeHtml(report, base);
            ReportFiles.prune(dir, keep);
            return file;
        } catch (IOException | RuntimeException e) {
            log.error("Could not write the report to {}: {}", dir, e.getMessage());
            return null;
        }
    }

    /** The HTML page is a convenience: a failure here must not hide the JSON report. */
    private void writeHtml(RunReport report, String base) {
        try {
            Path html = dir.resolve(base + ".html");
            Files.writeString(html, HtmlReportRenderer.render(report), StandardCharsets.UTF_8);
            Files.copy(html, dir.resolve("latest.html"), StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException | RuntimeException e) {
            log.warn("Could not write the HTML report to {}: {}", dir, e.getMessage());
        }
    }
}
