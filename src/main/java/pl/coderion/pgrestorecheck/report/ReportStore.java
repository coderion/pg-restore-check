package pl.coderion.pgrestorecheck.report;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * Read side of the report directory: the reports written by {@link ReportWriter}, parsed back into
 * {@link RunReport}s. There is no database; the directory is the history. Parsed reports are cached
 * by file modification time, and a file that cannot be parsed is skipped (and logged once).
 */
public class ReportStore {

    private static final Logger log = LoggerFactory.getLogger(ReportStore.class);

    /** A report together with its id (the file name without the extension). */
    public record Stored(String id, RunReport report) {}

    private record Cached(long modified, long size, RunReport report) {}

    private final Path dir;
    private final ObjectMapper mapper =
            JsonMapper.builder()
                    // reports written by a newer version may carry fields this one does not know
                    .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                    .build();
    private final Map<String, Cached> cache = new ConcurrentHashMap<>();

    public ReportStore(Path dir) {
        this.dir = dir;
    }

    public ObjectMapper mapper() {
        return mapper;
    }

    /** The newest {@code limit} readable reports, newest first. */
    public List<Stored> recent(int limit) {
        List<String> ids = ReportFiles.ids(dir);
        cache.keySet().retainAll(Set.copyOf(ids));
        List<Stored> result = new ArrayList<>();
        for (String id : ids) {
            if (result.size() >= limit) {
                break;
            }
            load(id).ifPresent(r -> result.add(new Stored(id, r)));
        }
        return result;
    }

    /** The report with this id, or empty if the id is malformed, unknown or unreadable. */
    public Optional<Stored> find(String id) {
        if (!ReportFiles.isValidId(id)) {
            return Optional.empty();
        }
        return load(id).map(r -> new Stored(id, r));
    }

    /** The stored JSON document exactly as it is on disk. */
    public Optional<byte[]> rawJson(String id) {
        if (!ReportFiles.isValidId(id)) {
            return Optional.empty();
        }
        try {
            return Optional.of(Files.readAllBytes(dir.resolve(id + ".json")));
        } catch (IOException e) {
            return Optional.empty();
        }
    }

    private Optional<RunReport> load(String id) {
        Path file = dir.resolve(id + ".json");
        try {
            long modified = Files.getLastModifiedTime(file).toMillis();
            long size = Files.size(file);
            Cached hit = cache.get(id);
            if (hit != null && hit.modified() == modified && hit.size() == size) {
                return Optional.ofNullable(hit.report());
            }
            RunReport report = null;
            try {
                report = mapper.readValue(file.toFile(), RunReport.class);
            } catch (RuntimeException e) {
                log.warn(
                        "Report {} is unreadable and is ignored: {}",
                        file.getFileName(),
                        e.getMessage());
            }
            cache.put(id, new Cached(modified, size, report));
            return Optional.ofNullable(report);
        } catch (IOException e) {
            cache.remove(id);
            return Optional.empty();
        }
    }
}
