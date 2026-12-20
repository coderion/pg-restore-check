package pl.coderion.pgrestorecheck.report;

import java.io.IOException;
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

/** Writes {@code report-<timestamp>-<run id>.json} and refreshes {@code latest.json}. */
public class ReportWriter {

    private static final Logger log = LoggerFactory.getLogger(ReportWriter.class);
    private static final DateTimeFormatter STAMP =
            DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC);

    private final ObjectMapper mapper =
            JsonMapper.builder().enable(SerializationFeature.INDENT_OUTPUT).build();
    private final Path dir;

    public ReportWriter(Path dir) {
        this.dir = dir;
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
            Path file =
                    dir.resolve(
                            "report-"
                                    + STAMP.format(report.startedAt())
                                    + "-"
                                    + report.runId()
                                    + ".json");
            mapper.writeValue(file.toFile(), report);
            Files.copy(file, dir.resolve("latest.json"), StandardCopyOption.REPLACE_EXISTING);
            return file;
        } catch (IOException | RuntimeException e) {
            log.error("Could not write the report to {}: {}", dir, e.getMessage());
            return null;
        }
    }
}
