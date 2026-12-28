package pl.coderion.pgrestorecheck.notify;

import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import pl.coderion.pgrestorecheck.report.RunReport;
import pl.coderion.pgrestorecheck.report.RunStatus;

/**
 * Calls every {@link Notifier}: always on failure, on success only when {@code notify.on-success}
 * is set.
 */
public class NotificationDispatcher {

    private static final Logger log = LoggerFactory.getLogger(NotificationDispatcher.class);

    private final List<Notifier> notifiers;
    private final boolean onSuccess;

    public NotificationDispatcher(List<Notifier> notifiers, boolean onSuccess) {
        this.notifiers = notifiers;
        this.onSuccess = onSuccess;
    }

    public void dispatch(RunReport report) {
        if (report.status() == RunStatus.OK && !onSuccess) {
            return;
        }
        for (Notifier n : notifiers) {
            try {
                n.notify(report);
            } catch (NotificationException e) {
                log.error("Notifier '{}' failed: {}", n.name(), e.getMessage());
            } catch (Exception e) {
                log.error("Notifier '{}' failed: {}", n.name(), e.getClass().getSimpleName());
            }
        }
    }
}
