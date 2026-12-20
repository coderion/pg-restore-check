package pl.coderion.pgrestorecheck.app;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.ExitCodeGenerator;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import pl.coderion.pgrestorecheck.config.ConfigValidator;
import pl.coderion.pgrestorecheck.config.ConfigurationException;
import pl.coderion.pgrestorecheck.config.RestoreCheckProperties;

/**
 * {@code run-once} mode: one check, then exit with 0 (OK), 1 (check failed) or 2
 * (configuration/environment error).
 */
@Component
@ConditionalOnProperty(
        name = "pg-restore-check.mode",
        havingValue = "run-once",
        matchIfMissing = true)
public class RunOnceRunner implements ApplicationRunner, ExitCodeGenerator {

    private static final Logger log = LoggerFactory.getLogger(RunOnceRunner.class);

    private final RestoreCheckService service;
    private final RestoreCheckProperties props;
    private volatile int exitCode = 2;

    public RunOnceRunner(RestoreCheckService service, RestoreCheckProperties props) {
        this.service = service;
        this.props = props;
    }

    @Override
    public void run(ApplicationArguments args) {
        try {
            ConfigValidator.validate(props);
            exitCode = service.run().status().exitCode();
        } catch (ConfigurationException e) {
            log.error(e.getMessage());
            exitCode = 2;
        } catch (Exception e) {
            log.error("Run failed unexpectedly", e);
            exitCode = 2;
        }
    }

    @Override
    public int getExitCode() {
        return exitCode;
    }
}
