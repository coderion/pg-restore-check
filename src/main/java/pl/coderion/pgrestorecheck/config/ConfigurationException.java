package pl.coderion.pgrestorecheck.config;

/** Thrown when the configuration is invalid; maps to exit code 2. */
public class ConfigurationException extends RuntimeException {

    public ConfigurationException(String message) {
        super(message);
    }
}
