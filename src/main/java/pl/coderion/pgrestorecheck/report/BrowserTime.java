package pl.coderion.pgrestorecheck.report;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;

/**
 * Shows the times of the web UI in the time zone of the browser. Times are written in UTC inside
 * {@code <time>} elements and one small inline script rewrites them; without JavaScript they stay
 * in UTC. The Content-Security-Policy allows exactly this script, by its hash, and nothing else.
 */
final class BrowserTime {

    static final String SCRIPT =
            """
            document.querySelectorAll('time[datetime]').forEach(function (e) {
              var d = new Date(e.getAttribute('datetime'));
              if (isNaN(d)) return;
              var p = function (n) { return String(n).padStart(2, '0'); };
              var zone = new Intl.DateTimeFormat('en-GB', {timeZoneName: 'short'})
                  .formatToParts(d).filter(function (x) { return x.type === 'timeZoneName'; })[0];
              e.textContent = d.getFullYear() + '-' + p(d.getMonth() + 1) + '-' + p(d.getDate())
                  + ' ' + p(d.getHours()) + ':' + p(d.getMinutes()) + ':' + p(d.getSeconds())
                  + (zone ? ' ' + zone.value : '');
            });
            """;

    /** The CSP source expression that lets the browser run {@link #SCRIPT}. */
    static final String CSP_SOURCE = "script-src 'sha256-" + sha256(SCRIPT) + "'";

    private BrowserTime() {}

    static String tag() {
        return "<script>" + SCRIPT + "</script>\n";
    }

    /** A {@code <time>} element; its text is the UTC time shown when no script runs. */
    static String element(Instant i) {
        return "<time datetime=\""
                + i.truncatedTo(ChronoUnit.SECONDS)
                + "\">"
                + HtmlReportRenderer.instant(i)
                + "</time>";
    }

    private static String sha256(String text) {
        try {
            byte[] digest =
                    MessageDigest.getInstance("SHA-256")
                            .digest(text.getBytes(StandardCharsets.UTF_8));
            return Base64.getEncoder().encodeToString(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
