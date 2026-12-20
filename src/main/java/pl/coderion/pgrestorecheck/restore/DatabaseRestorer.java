package pl.coderion.pgrestorecheck.restore;

import pl.coderion.pgrestorecheck.config.RestoreCheckProperties.Target;
import pl.coderion.pgrestorecheck.source.BackupHandle;

/** Restores a backup into a disposable database server of the target version. */
public interface DatabaseRestorer {

    /**
     * Verifies that the runtime (Docker) is usable.
     *
     * @throws EnvironmentException if it is not
     */
    void preflight();

    /** Removes containers left behind by interrupted runs; returns how many were removed. */
    int cleanupStale();

    /**
     * Starts a throwaway server, restores the backup and returns a handle to it.
     *
     * @throws RestoreException if the server does not start or the restore fails
     */
    RestoredDatabase restore(Target target, BackupHandle backup, DumpInfo dump, String runId);

    /** The runtime needed to restore is not available (not a problem with the backup itself). */
    class EnvironmentException extends RuntimeException {
        public EnvironmentException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
