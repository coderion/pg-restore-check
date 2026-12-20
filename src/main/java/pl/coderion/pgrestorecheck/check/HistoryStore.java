package pl.coderion.pgrestorecheck.check;

import java.time.Instant;
import java.util.Map;

/** Persists what the last successful run saw, so that later runs can detect shrinking data. */
public interface HistoryStore {

    /** Row counts per table from the last successful run of the given target. */
    Map<String, Long> previousRowCounts(String target);

    /** Time of the last successful run, or {@code null}. */
    Instant lastSuccess();

    /** Stores the row counts and success time of a fully successful run. */
    void recordSuccess(Instant at, Map<String, Map<String, Long>> rowCountsByTarget);
}
