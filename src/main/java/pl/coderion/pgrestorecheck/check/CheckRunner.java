package pl.coderion.pgrestorecheck.check;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import pl.coderion.pgrestorecheck.config.RestoreCheckProperties.CheckSpec;

/**
 * Builds the configured checks (always starting with connectivity) and runs them with timing and
 * error handling.
 */
public class CheckRunner {

    private static final Logger log = LoggerFactory.getLogger(CheckRunner.class);

    private final List<CheckProvider> providers;

    public CheckRunner(List<CheckProvider> providers) {
        this.providers = providers;
    }

    public List<Check> build(List<CheckSpec> specs) {
        List<Check> checks = new ArrayList<>();
        checks.add(new ConnectivityCheck());
        for (CheckSpec spec : specs) {
            Collection<Check> created = new ArrayList<>();
            for (CheckProvider provider : providers) {
                created.addAll(provider.create(spec));
            }
            checks.addAll(created);
        }
        return checks;
    }

    public List<CheckResult> run(List<Check> checks, CheckContext ctx) {
        List<CheckResult> results = new ArrayList<>();
        for (Check check : checks) {
            long start = System.nanoTime();
            CheckOutcome outcome;
            try {
                outcome = check.run(ctx);
            } catch (Exception e) {
                outcome =
                        CheckOutcome.fail(
                                "error: " + e.getClass().getSimpleName() + ": " + e.getMessage());
            }
            long ms = (System.nanoTime() - start) / 1_000_000;
            log.info(
                    "Check [{}] {} in {} ms: {}",
                    check.name(),
                    outcome.passed() ? "passed" : "FAILED",
                    ms,
                    outcome.message());
            results.add(
                    new CheckResult(
                            check.name(),
                            outcome.passed() ? CheckStatus.PASSED : CheckStatus.FAILED,
                            ms,
                            outcome.message()));
            if (check instanceof ConnectivityCheck && !outcome.passed()) {
                break; // nothing else can work without a connection
            }
        }
        return results;
    }
}
