package pl.coderion.pgrestorecheck.config;

import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

import jakarta.mail.internet.AddressException;
import jakarta.mail.internet.InternetAddress;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.util.unit.DataSize;

import pl.coderion.pgrestorecheck.config.RestoreCheckProperties.CheckSpec;
import pl.coderion.pgrestorecheck.config.RestoreCheckProperties.MailSecurity;
import pl.coderion.pgrestorecheck.config.RestoreCheckProperties.Mode;
import pl.coderion.pgrestorecheck.config.RestoreCheckProperties.Source;
import pl.coderion.pgrestorecheck.config.RestoreCheckProperties.Target;

/** Fail-fast validation of {@link RestoreCheckProperties} with readable messages. */
public final class ConfigValidator {

    private static final Pattern EXTENSION = Pattern.compile("[A-Za-z0-9_\\-]+");

    private static final DataSize MIN_SHM_SIZE = DataSize.ofMegabytes(1);

    private ConfigValidator() {}

    public static List<String> findProblems(RestoreCheckProperties p) {
        List<String> errors = new ArrayList<>();
        validateSource(p.source(), errors);
        if (p.targets().isEmpty()) {
            errors.add("targets: at least one target is required");
        }
        Set<String> names = new HashSet<>();
        for (Target t : p.targets()) {
            if (t.image() == null || t.image().isBlank()) {
                errors.add("targets: 'image' is required for every target");
            }
            if (t.name() != null && !names.add(t.name())) {
                errors.add("targets: duplicate target name '" + t.name() + "'");
            }
            if (t.jobs() < 1) {
                errors.add("targets[" + t.name() + "].jobs must be >= 1");
            }
            // a number without a unit is read as bytes, and Docker replaces 0 with its own default
            if (t.shmSize().toBytes() < MIN_SHM_SIZE.toBytes()) {
                errors.add(
                        "targets["
                                + t.name()
                                + "].shm-size must be at least 1MB; write it with a unit, for"
                                + " example 512MB");
            }
            for (String ext : t.extensions()) {
                if (!EXTENSION.matcher(ext).matches()) {
                    errors.add(
                            "targets["
                                    + t.name()
                                    + "].extensions: invalid extension name '"
                                    + ext
                                    + "'");
                }
            }
        }
        for (CheckSpec c : p.checks()) {
            validateCheck(c, errors);
        }
        if (p.mode() == Mode.SCHEDULED
                && (p.schedule() == null || !CronExpression.isValidExpression(p.schedule()))) {
            errors.add(
                    "schedule: a valid Spring cron expression (6 fields) is required in scheduled mode");
        }
        if (p.keepReports() < 0) {
            errors.add("keep-reports must be >= 0 (0 keeps every report)");
        }
        validateWeb(p, errors);
        validateNotify(p, errors);
        return errors;
    }

    private static void validateNotify(RestoreCheckProperties p, List<String> errors) {
        var webhook = p.notifications().webhook();
        if (webhook != null && isBlank(webhook.urlEnv())) {
            errors.add("notify.webhook.url-env is required when notify.webhook is set");
        }
        var email = p.notifications().email();
        if (email == null) {
            return;
        }
        if (isBlank(email.host()) || isBlank(email.from()) || email.to().isEmpty()) {
            errors.add("notify.email needs host, from and at least one address in to");
        }
        if (!isBlank(email.from()) && !isMailAddress(email.from())) {
            errors.add("notify.email.from: not an e-mail address: " + email.from());
        }
        for (String to : email.to()) {
            if (!isMailAddress(to)) {
                errors.add("notify.email.to: not an e-mail address: " + to);
            }
        }
        if (isBlank(email.username()) != isBlank(email.passwordFromEnv())) {
            errors.add("notify.email.username and password-from-env must be set together");
        }
        if (email.security() == MailSecurity.NONE && !isBlank(email.username())) {
            errors.add("notify.email: security none would send the password unencrypted");
        }
    }

    private static boolean isMailAddress(String value) {
        try {
            var address = new InternetAddress(value, true);
            address.validate();
            return true;
        } catch (AddressException e) {
            return false;
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private static void validateWeb(RestoreCheckProperties p, List<String> errors) {
        var web = p.web();
        var auth = web.auth();
        boolean hasUser = auth.username() != null && !auth.username().isBlank();
        boolean hasPassword = auth.passwordFromEnv() != null && !auth.passwordFromEnv().isBlank();
        if (auth.enabled()) {
            if (!hasUser || !hasPassword) {
                errors.add(
                        "web.auth.enabled needs both web.auth.username and web.auth.password-from-env");
            }
            if (!web.enabled()) {
                errors.add("web.auth.enabled needs web.enabled: true");
            }
        } else if (hasUser || hasPassword) {
            // credentials that are configured but not applied would leave the UI open by mistake
            errors.add(
                    "web.auth.username / password-from-env are set but web.auth.enabled is false:"
                            + " set web.auth.enabled: true to require a login");
        }
        if (!web.enabled()) {
            return;
        }
        if (p.mode() != Mode.SCHEDULED) {
            errors.add("web.enabled needs mode: scheduled (run-once never starts a web server)");
        }
        if (web.recentRuns() < 1 || web.recentRuns() > 1000) {
            errors.add("web.recent-runs must be between 1 and 1000");
        }
    }

    public static void validate(RestoreCheckProperties p) {
        List<String> problems = findProblems(p);
        if (!problems.isEmpty()) {
            throw new ConfigurationException(
                    "Invalid configuration:\n - " + String.join("\n - ", problems));
        }
    }

    private static void validateSource(Source s, List<String> errors) {
        if (s.type() == null) {
            errors.add(
                    "source.type is required (local | s3 | sftp | http) when options of a remote"
                            + " source are set");
            return;
        }
        switch (s.type()) {
            case LOCAL -> {
                if (s.path() == null) {
                    errors.add("source.path is required for the local source");
                } else if (!Files.isDirectory(s.path())) {
                    errors.add(
                            "source.path is not an existing directory: "
                                    + s.path()
                                    + " (the source is local: mount your backups there or set"
                                    + " source.path)");
                }
            }
            case S3 -> {
                if (s.bucket() == null || s.bucket().isBlank()) {
                    errors.add("source.bucket is required for the s3 source");
                }
            }
            case SFTP -> validateSftp(s, errors);
            case HTTP -> {
                if (s.url() == null || s.url().isBlank()) {
                    errors.add("source.url is required for the http source");
                }
                if (s.auth() != null
                        && (s.auth().valueFromEnv() == null || s.auth().valueFromEnv().isBlank())) {
                    errors.add("source.auth.value-from-env is required when source.auth is set");
                }
            }
        }
        if (s.maxRetries() < 0) {
            errors.add("source.max-retries must be >= 0");
        }
        validateDecryption(s.decryption(), errors);
        validatePhysical(s.physical(), errors);
    }

    private static void validatePhysical(RestoreCheckProperties.Physical ph, List<String> errors) {
        if (ph == null) {
            return;
        }
        if (ph.walPath() == null) {
            errors.add("source.physical.wal-path is required");
        } else if (!Files.isDirectory(ph.walPath())) {
            errors.add("source.physical.wal-path is not an existing directory: " + ph.walPath());
        }
        if (ph.database() == null || ph.database().isBlank()) {
            errors.add("source.physical.database is required");
        }
    }

    private static void validateDecryption(
            RestoreCheckProperties.Decryption d, List<String> errors) {
        if (d == null) {
            return;
        }
        boolean hasFile = d.identityFileFromEnv() != null && !d.identityFileFromEnv().isBlank();
        boolean hasKey = d.identityFromEnv() != null && !d.identityFromEnv().isBlank();
        if (hasFile == hasKey) {
            errors.add(
                    "source.decryption: set exactly one of identity-file-from-env (the variable holds"
                            + " the path of the age identity file) or identity-from-env (the variable"
                            + " holds the key)");
        }
        if (d.command() == null || d.command().isBlank()) {
            errors.add("source.decryption.command must not be blank");
        }
        if (d.timeout() == null || d.timeout().isNegative() || d.timeout().isZero()) {
            errors.add("source.decryption.timeout must be positive");
        }
    }

    private static void validateSftp(Source s, List<String> errors) {
        if (s.host() == null || s.host().isBlank()) {
            errors.add("source.host is required for the sftp source");
        }
        if (s.username() == null || s.username().isBlank()) {
            errors.add("source.username is required for the sftp source");
        }
        if (s.remoteDir() == null || s.remoteDir().isBlank()) {
            errors.add("source.remote-dir is required for the sftp source");
        }
        if (s.port() < 1 || s.port() > 65535) {
            errors.add("source.port must be between 1 and 65535");
        }
        boolean hasKey = s.privateKeyFileFromEnv() != null && !s.privateKeyFileFromEnv().isBlank();
        boolean hasPassword = s.passwordFromEnv() != null && !s.passwordFromEnv().isBlank();
        if (!hasKey && !hasPassword) {
            errors.add(
                    "source: set private-key-file-from-env or password-from-env for the sftp source");
        }
        if (s.knownHostsFile() == null && !s.insecureSkipHostKeyCheck()) {
            errors.add(
                    "source.known-hosts-file is required for the sftp source (or set"
                            + " insecure-skip-host-key-check: true, which is not recommended)");
        }
    }

    private static void validateCheck(CheckSpec c, List<String> errors) {
        boolean any = false;
        if (c.sql() != null) {
            any = true;
            if (c.expect() == null || c.expect().isBlank()) {
                errors.add("checks: 'expect' is required together with 'sql'");
            }
        }
        if (c.table() != null) {
            any = true;
        } else if (c.minRows() != null
                || c.maxRows() != null
                || c.maxDropPercent() != null
                || c.freshnessColumn() != null) {
            errors.add(
                    "checks: 'table' is required for min-rows/max-rows/max-drop-percent/freshness-column");
        }
        if (c.freshnessColumn() != null && c.freshnessMaxAge() == null) {
            errors.add("checks: 'freshness-max-age' is required together with 'freshness-column'");
        }
        if (Boolean.TRUE.equals(c.foreignKeys())
                || !c.indexes().isEmpty()
                || !c.constraints().isEmpty()) {
            any = true;
        }
        if (!any) {
            errors.add(
                    "checks: every entry needs one of table, sql, foreign-keys, indexes or constraints");
        }
    }
}
