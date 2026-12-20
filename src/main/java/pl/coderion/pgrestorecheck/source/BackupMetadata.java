package pl.coderion.pgrestorecheck.source;

import java.time.Instant;

/**
 * Metadata describing a fetched backup.
 *
 * @param name           file or object name
 * @param sizeBytes      size in bytes
 * @param lastModified   modification time of the backup, {@code null} if it cannot be determined
 * @param expectedSha256 expected SHA-256 (lower-case hex) or {@code null} when no checksum was configured
 */
public record BackupMetadata(String name, long sizeBytes, Instant lastModified, String expectedSha256) {
}
