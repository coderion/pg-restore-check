package pl.coderion.pgrestorecheck.notify;

import pl.coderion.pgrestorecheck.report.RunReport;

/**
 * Delivers the result of a run to people. Implement it (e.g. e-mail, Slack) and register it as a
 * bean.
 */
public interface Notifier {

    String name();

    /** Sends the notification. Implementations must not log secrets such as webhook URLs. */
    void notify(RunReport report) throws Exception;
}
