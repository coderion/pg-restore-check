package pl.coderion.pgrestorecheck.check;

/**
 * A verification executed against the restored database. Implement this interface and register a
 * {@link CheckProvider} bean to add your own checks.
 */
public interface Check {

    /** Human readable, stable name shown in the report. */
    String name();

    /**
     * Runs the check. Exceptions are caught by the runner and reported as a failed check.
     */
    CheckOutcome run(CheckContext context) throws Exception;
}
