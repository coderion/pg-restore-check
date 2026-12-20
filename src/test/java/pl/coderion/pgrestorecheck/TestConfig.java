package pl.coderion.pgrestorecheck;

import java.util.Map;

import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

import pl.coderion.pgrestorecheck.config.RestoreCheckProperties;

/**
 * Builds {@link RestoreCheckProperties} from flat property maps, exactly as Spring would from YAML.
 */
public final class TestConfig {

    private TestConfig() {}

    public static RestoreCheckProperties bind(Map<String, Object> props) {
        return new Binder(new MapConfigurationPropertySource(props))
                .bind("pg-restore-check", RestoreCheckProperties.class)
                .get();
    }
}
