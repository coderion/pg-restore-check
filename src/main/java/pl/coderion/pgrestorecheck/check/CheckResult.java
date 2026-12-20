package pl.coderion.pgrestorecheck.check;

/** A check outcome together with its name and duration, as stored in the report. */
public record CheckResult(String name, CheckStatus status, long durationMs, String message) {
}
