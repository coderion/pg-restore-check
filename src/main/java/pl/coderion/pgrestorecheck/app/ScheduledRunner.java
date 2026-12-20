package pl.coderion.pgrestorecheck.app;

import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import pl.coderion.pgrestorecheck.config.ConfigValidator;
import pl.coderion.pgrestorecheck.config.RestoreCheckProperties;

/** {@code scheduled} mode: runs the check on a cron schedule while serving Prometheus metrics. */
@Component
@EnableScheduling
@ConditionalOnProperty(name = "pg-restore-check.mode", havingValue = "scheduled")
public class ScheduledRunner implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(ScheduledRunner.class);

    private final RestoreCheckService service;
    private final RestoreCheckProperties props;

    public ScheduledRunner(RestoreCheckService service, RestoreCheckProperties props) {
        this.service = service;
        this.props = props;
    }

    @PostConstruct
    void validate() {
        ConfigValidator.validate(props);
    }

    @Override
    public void run(ApplicationArguments args) {
        log.info("Scheduled mode, cron '{}'", props.schedule());
        if (props.runOnStartup()) {
            runSafely();
        }
    }

    @Scheduled(cron = "${pg-restore-check.schedule}", zone = "${pg-restore-check.schedule-zone:}")
    public void scheduledRun() {
        runSafely();
    }

    private void runSafely() {
        try {
            service.run();
        } catch (Exception e) {
            log.error("Scheduled run failed unexpectedly", e);
        }
    }
}
