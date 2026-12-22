package pl.coderion.pgrestorecheck.web;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import pl.coderion.pgrestorecheck.config.ConfigurationException;
import pl.coderion.pgrestorecheck.config.RestoreCheckProperties;

/**
 * Optional HTTP Basic authentication for the web UI, switched on with {@code web.auth.enabled}
 * ({@code web.auth.username} and {@code web.auth.password-from-env}); it does not apply to the
 * actuator endpoints. The web UI fails closed: if a password is configured but its variable is
 * empty, the application does not start.
 *
 * <p>Basic authentication sends the credentials with every request, so serve the UI over TLS (a
 * reverse proxy) when it is reachable over a network.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "pg-restore-check.web", name = "enabled", havingValue = "true")
class WebUiSecurity implements WebMvcConfigurer {

    private final BasicAuth auth;

    WebUiSecurity(RestoreCheckProperties props, Environment env) {
        var config = props.web().auth();
        if (!config.enabled()) {
            this.auth = null;
            return;
        }
        String password = env.getProperty(config.passwordFromEnv());
        if (password == null || password.isEmpty()) {
            throw new ConfigurationException(
                    "Environment variable "
                            + config.passwordFromEnv()
                            + " (web.auth.password-from-env) is not set");
        }
        this.auth = new BasicAuth(config.username(), password);
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        if (auth != null) {
            registry.addInterceptor(auth).addPathPatterns("/", "/ui", "/ui/**", "/api/**");
        }
    }

    /** Compares SHA-256 digests with {@link MessageDigest#isEqual}, which takes constant time. */
    static final class BasicAuth implements HandlerInterceptor {

        private final byte[] userDigest;
        private final byte[] passwordDigest;

        BasicAuth(String username, String password) {
            this.userDigest = sha256(username);
            this.passwordDigest = sha256(password);
        }

        @Override
        public boolean preHandle(
                HttpServletRequest request, HttpServletResponse response, Object handler)
                throws Exception {
            if (authorized(request.getHeader("Authorization"))) {
                return true;
            }
            response.setHeader(
                    "WWW-Authenticate", "Basic realm=\"pg-restore-check\", charset=\"UTF-8\"");
            response.setHeader("Cache-Control", "no-store");
            response.sendError(HttpServletResponse.SC_UNAUTHORIZED);
            return false;
        }

        private boolean authorized(String header) {
            if (header == null || !header.regionMatches(true, 0, "Basic ", 0, 6)) {
                return false;
            }
            String decoded;
            try {
                decoded =
                        new String(
                                Base64.getDecoder().decode(header.substring(6).trim()),
                                StandardCharsets.UTF_8);
            } catch (IllegalArgumentException e) {
                return false;
            }
            int colon = decoded.indexOf(':');
            if (colon < 0) {
                return false;
            }
            // both comparisons are always evaluated, so timing does not reveal which one failed
            boolean userOk = MessageDigest.isEqual(userDigest, sha256(decoded.substring(0, colon)));
            boolean passwordOk =
                    MessageDigest.isEqual(passwordDigest, sha256(decoded.substring(colon + 1)));
            return userOk & passwordOk;
        }

        private static byte[] sha256(String value) {
            try {
                return MessageDigest.getInstance("SHA-256")
                        .digest(value.getBytes(StandardCharsets.UTF_8));
            } catch (java.security.NoSuchAlgorithmException e) {
                throw new IllegalStateException(e);
            }
        }
    }
}
