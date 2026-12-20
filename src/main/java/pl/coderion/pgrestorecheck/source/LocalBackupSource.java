package pl.coderion.pgrestorecheck.source;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import java.util.stream.Stream;

import pl.coderion.pgrestorecheck.config.RestoreCheckProperties.Source;

/**
 * Newest file in a local (or network-mounted) directory matching a glob/regex. The file is used in
 * place, read-only, and is never deleted.
 */
public final class LocalBackupSource implements BackupSource {

    private final Source cfg;

    public LocalBackupSource(Source cfg) {
        this.cfg = cfg;
    }

    @Override
    public String type() {
        return "local";
    }

    @Override
    public BackupHandle fetch() {
        Path dir = cfg.path();
        Predicate<String> matcher = NameMatcher.of(cfg.pattern());
        String suffix = cfg.checksumSuffix();
        List<Path> candidates;
        try (Stream<Path> files = Files.list(dir)) {
            candidates =
                    files.filter(Files::isRegularFile)
                            .filter(p -> matcher.test(p.getFileName().toString()))
                            .filter(p ->
                                    suffix == null
                                            || suffix.isBlank()
                                            || !p.getFileName().toString().endsWith(suffix))
                            .toList();
        } catch (IOException e) {
            throw new BackupSourceException(
                    "Cannot list backup directory " + dir + ": " + e.getMessage(), e);
        }
        Path newest =
                candidates.stream()
                        .max(
                                Comparator.comparing(LocalBackupSource::mtime)
                                        .thenComparing(p -> p.getFileName().toString()))
                        .orElseThrow(() ->
                                new BackupSourceException(
                                        "No file matching '"
                                                + cfg.pattern()
                                                + "' found in "
                                                + dir));
        try {
            BasicFileAttributes attrs = Files.readAttributes(newest, BasicFileAttributes.class);
            String expected =
                    ChecksumVerifier.resolveExpected(
                            cfg,
                            sfx ->
                                    Files.readString(
                                            newest.resolveSibling(newest.getFileName() + sfx)),
                            Map.of());
            return new BackupHandle(
                    newest,
                    new BackupMetadata(
                            newest.getFileName().toString(),
                            attrs.size(),
                            attrs.lastModifiedTime().toInstant(),
                            expected),
                    null);
        } catch (IOException e) {
            throw new BackupSourceException(
                    "Cannot read backup file " + newest + ": " + e.getMessage(), e);
        }
    }

    private static long mtime(Path p) {
        try {
            return Files.getLastModifiedTime(p).toMillis();
        } catch (IOException e) {
            return 0;
        }
    }
}
