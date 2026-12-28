package pl.coderion.pgrestorecheck.notify;

import java.nio.charset.StandardCharsets;
import java.util.Properties;
import java.util.function.Function;

import jakarta.mail.MessagingException;
import jakarta.mail.internet.MimeMessage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.mail.MailException;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.mail.javamail.MimeMessageHelper;

import pl.coderion.pgrestorecheck.config.RestoreCheckProperties.Email;
import pl.coderion.pgrestorecheck.config.RestoreCheckProperties.MailSecurity;
import pl.coderion.pgrestorecheck.report.RunReport;

/** Sends a plain text e-mail over SMTP. The password is read from an environment variable. */
public class EmailNotifier implements Notifier {

    private static final Logger log = LoggerFactory.getLogger(EmailNotifier.class);
    private static final String TIMEOUT_MILLIS = "15000";

    private final Email email;
    private final Function<String, String> env;

    public EmailNotifier(Email email) {
        this(email, System::getenv);
    }

    public EmailNotifier(Email email, Function<String, String> env) {
        this.email = email;
        this.env = env;
    }

    @Override
    public String name() {
        return "email";
    }

    @Override
    public void notify(RunReport report) throws Exception {
        JavaMailSenderImpl sender = sender();
        Properties mail = sender.getJavaMailProperties();
        String password = null;
        if (email.username() != null && !email.username().isBlank()) {
            password = env.apply(email.passwordFromEnv());
            if (password == null || password.isBlank()) {
                log.warn(
                        "E-mail notification skipped: environment variable {} is not set",
                        email.passwordFromEnv());
                return;
            }
            // a secrets file often ends with a newline; spaces may belong to the password
            password = password.replaceAll("[\\r\\n]+$", "");
            sender.setUsername(email.username());
            sender.setPassword(password);
            mail.setProperty("mail.smtp.auth", "true");
        }
        try {
            MimeMessage message = sender.createMimeMessage();
            var helper = new MimeMessageHelper(message, false, StandardCharsets.UTF_8.name());
            helper.setFrom(email.from());
            helper.setTo(email.to().toArray(String[]::new));
            helper.setSubject(subject(report));
            // the asterisks of the chat markup mean nothing in plain text
            helper.setText(RunSummary.text(report).replaceFirst("^\\*(.*)\\*\n", "$1\n"));
            sender.send(message);
        } catch (MailException | MessagingException e) {
            throw new NotificationException(reason(e, password));
        }
    }

    /** The connection settings, without the login. */
    JavaMailSenderImpl sender() {
        JavaMailSenderImpl sender = new JavaMailSenderImpl();
        sender.setHost(email.host());
        sender.setPort(email.port() != null ? email.port() : email.security().defaultPort());
        sender.setDefaultEncoding(StandardCharsets.UTF_8.name());
        Properties mail = sender.getJavaMailProperties();
        mail.setProperty("mail.smtp.connectiontimeout", TIMEOUT_MILLIS);
        mail.setProperty("mail.smtp.timeout", TIMEOUT_MILLIS);
        mail.setProperty("mail.smtp.writetimeout", TIMEOUT_MILLIS);
        // one stale address must not keep the alert from everybody else
        mail.setProperty("mail.smtp.sendpartial", "true");
        if (email.security() == MailSecurity.STARTTLS) {
            mail.setProperty("mail.smtp.starttls.enable", "true");
            // never fall back to plain text
            mail.setProperty("mail.smtp.starttls.required", "true");
            mail.setProperty("mail.smtp.ssl.checkserveridentity", "true");
        } else if (email.security() == MailSecurity.TLS) {
            mail.setProperty("mail.smtp.ssl.enable", "true");
            mail.setProperty("mail.smtp.ssl.checkserveridentity", "true");
        }
        return sender;
    }

    /** The innermost cause, for example the reply of the server, on one line. */
    static String reason(Exception failure, String password) {
        Throwable cause = failure;
        if (failure instanceof MailSendException send && send.getMessageExceptions().length > 0) {
            cause = send.getMessageExceptions()[0];
        }
        // jakarta.mail chains the reason of each refused address with getNextException
        while (true) {
            Throwable next =
                    cause instanceof MessagingException m && m.getNextException() != null
                            ? m.getNextException()
                            : cause.getCause();
            if (next == null || next == cause) {
                break;
            }
            cause = next;
        }
        String text = cause.getClass().getSimpleName() + ": " + cause.getMessage();
        if (password != null) {
            text = text.replace(password, "***");
        }
        text = text.replaceAll("\\s+", " ").strip();
        return text.length() > 300 ? text.substring(0, 300) : text;
    }

    static String subject(RunReport report) {
        String subject = "pg-restore-check: " + report.status();
        if (report.source() != null && report.source().file() != null) {
            subject += " (" + report.source().file() + ")";
        }
        return subject;
    }
}
