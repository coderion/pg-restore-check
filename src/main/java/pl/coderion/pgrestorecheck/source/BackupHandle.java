package pl.coderion.pgrestorecheck.source;

import java.nio.file.Path;

import pl.coderion.pgrestorecheck.util.TempFiles;

/**
 * A backup file ready to be restored. Closing the handle removes temporary data created for it;
 * files that belong to the user (local source) are never deleted.
 */
public final class BackupHandle implements AutoCloseable {

    private final Path file;
    private final BackupMetadata metadata;
    private final Path cleanupRoot;

    /**
     * @param file readable backup file
     * @param metadata metadata of the backup
     * @param cleanupRoot temporary directory to delete on close, or {@code null} if nothing is
     *     owned
     */
    public BackupHandle(Path file, BackupMetadata metadata, Path cleanupRoot) {
        this.file = file;
        this.metadata = metadata;
        this.cleanupRoot = cleanupRoot;
    }

    public Path file() {
        return file;
    }

    public BackupMetadata metadata() {
        return metadata;
    }

    @Override
    public void close() {
        TempFiles.deleteQuietly(cleanupRoot);
    }
}
