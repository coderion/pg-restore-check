package pl.coderion.pgrestorecheck.app;

import java.time.Clock;

import com.github.dockerjava.api.DockerClient;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import pl.coderion.pgrestorecheck.check.BuiltInCheckProvider;
import pl.coderion.pgrestorecheck.check.CheckProvider;
import pl.coderion.pgrestorecheck.check.CheckRunner;
import pl.coderion.pgrestorecheck.check.FileHistoryStore;
import pl.coderion.pgrestorecheck.check.HistoryStore;
import pl.coderion.pgrestorecheck.config.RestoreCheckProperties;
import pl.coderion.pgrestorecheck.metrics.RestoreCheckMetrics;
import pl.coderion.pgrestorecheck.notify.EmailNotifier;
import pl.coderion.pgrestorecheck.notify.GoogleChatNotifier;
import pl.coderion.pgrestorecheck.notify.NotificationDispatcher;
import pl.coderion.pgrestorecheck.notify.Notifier;
import pl.coderion.pgrestorecheck.notify.SlackNotifier;
import pl.coderion.pgrestorecheck.notify.WebhookNotifier;
import pl.coderion.pgrestorecheck.report.ReportStore;
import pl.coderion.pgrestorecheck.report.ReportWriter;
import pl.coderion.pgrestorecheck.restore.DatabaseRestorer;
import pl.coderion.pgrestorecheck.restore.DockerClientFactory;
import pl.coderion.pgrestorecheck.restore.DockerDatabaseRestorer;
import pl.coderion.pgrestorecheck.source.BackupSourceFactory;

@Configuration(proxyBeanMethods = false)
public class AppConfiguration {

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    @Bean(destroyMethod = "close")
    DockerClient dockerClient(RestoreCheckProperties props) {
        return DockerClientFactory.create(props);
    }

    @Bean
    DatabaseRestorer databaseRestorer(DockerClient docker, RestoreCheckProperties props) {
        return new DockerDatabaseRestorer(docker, props);
    }

    @Bean
    BackupSourceFactory backupSourceFactory(RestoreCheckProperties props) {
        return new BackupSourceFactory(props);
    }

    @Bean
    CheckProvider builtInCheckProvider() {
        return new BuiltInCheckProvider();
    }

    @Bean
    CheckRunner checkRunner(ObjectProvider<CheckProvider> providers) {
        return new CheckRunner(providers.orderedStream().toList());
    }

    @Bean
    HistoryStore historyStore(RestoreCheckProperties props) {
        return new FileHistoryStore(props.reportDir().resolve("history.json"));
    }

    @Bean
    ReportWriter reportWriter(RestoreCheckProperties props) {
        return new ReportWriter(props.reportDir(), props.keepReports());
    }

    @Bean
    ReportStore reportStore(RestoreCheckProperties props) {
        return new ReportStore(props.reportDir());
    }

    @Bean
    RestoreCheckMetrics restoreCheckMetrics(
            MeterRegistry registry, HistoryStore history, RestoreCheckProperties props) {
        RestoreCheckMetrics metrics =
                new RestoreCheckMetrics(registry, props.metrics().tableRows());
        metrics.seedLastSuccess(history.lastSuccess());
        return metrics;
    }

    @Bean
    @ConditionalOnProperty(prefix = "pg-restore-check.notify", name = "google-chat-webhook-env")
    Notifier googleChatNotifier(RestoreCheckProperties props) {
        return new GoogleChatNotifier(props.notifications().googleChatWebhookEnv());
    }

    @Bean
    @ConditionalOnProperty(prefix = "pg-restore-check.notify", name = "slack-webhook-env")
    Notifier slackNotifier(RestoreCheckProperties props) {
        return new SlackNotifier(props.notifications().slackWebhookEnv());
    }

    @Bean
    @ConditionalOnProperty(prefix = "pg-restore-check.notify.webhook", name = "url-env")
    Notifier webhookNotifier(RestoreCheckProperties props) {
        var webhook = props.notifications().webhook();
        return new WebhookNotifier(
                webhook.urlEnv(), webhook.authorizationEnv(), webhook.allowInsecureHttp());
    }

    @Bean
    @ConditionalOnProperty(prefix = "pg-restore-check.notify.email", name = "host")
    Notifier emailNotifier(RestoreCheckProperties props) {
        return new EmailNotifier(props.notifications().email());
    }

    @Bean
    NotificationDispatcher notificationDispatcher(
            ObjectProvider<Notifier> notifiers, RestoreCheckProperties props) {
        return new NotificationDispatcher(
                notifiers.orderedStream().toList(), props.notifications().onSuccess());
    }

    @Bean
    RestoreCheckService restoreCheckService(
            RestoreCheckProperties props,
            BackupSourceFactory sourceFactory,
            DatabaseRestorer restorer,
            CheckRunner checkRunner,
            HistoryStore history,
            ReportWriter reportWriter,
            RestoreCheckMetrics metrics,
            NotificationDispatcher notifications,
            Clock clock) {
        return new RestoreCheckService(
                props,
                sourceFactory,
                restorer,
                checkRunner,
                history,
                reportWriter,
                metrics,
                notifications,
                clock);
    }
}
