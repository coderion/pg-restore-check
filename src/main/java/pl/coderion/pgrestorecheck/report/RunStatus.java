package pl.coderion.pgrestorecheck.report;

/** Overall result of a run. Maps to the process exit code in run-once mode. */
public enum RunStatus {
    /** Backup restored and every check passed (exit code 0). */
    OK(0),
    /** The backup is missing, stale, corrupted, did not restore or a check failed (exit code 1). */
    FAILED(1),
    /**
     * The tool could not do its job, e.g. Docker is unavailable or the configuration is invalid
     * (exit code 2).
     */
    ERROR(2);

    private final int exitCode;

    RunStatus(int exitCode) {
        this.exitCode = exitCode;
    }

    public int exitCode() {
        return exitCode;
    }
}
