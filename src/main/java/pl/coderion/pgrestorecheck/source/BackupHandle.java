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
    private final Runnable onClose;

    /**
     * @param file readable backup file
     * @param metadata metadata of the backup
     * @param cleanupRoot temporary directory to delete on close, or {@code null} if nothing is
     *     owned
     */
    public BackupHandle(Path file, BackupMetadata metadata, Path cleanupRoot) {
        this(file, metadata, cleanupRoot, null);
    }

    /**
     * @param onClose extra action run after the temporary data is removed (used by wrappers to
     *     close the handle they wrap), or {@code null}
     */
    public BackupHandle(Path file, BackupMetadata metadata, Path cleanupRoot, Runnable onClose) {
        this.file = file;
        this.metadata = metadata;
        this.cleanupRoot = cleanupRoot;
        this.onClose = onClose;
    }

    public Path file() {
        return file;
    }

    public BackupMetadata metadata() {
        return metadata;
    }

    @Override
    public void close() {
        try {
            TempFiles.deleteQuietly(cleanupRoot);
        } finally {
            if (onClose != null) {
                onClose.run();
            }
        }
    }
}
