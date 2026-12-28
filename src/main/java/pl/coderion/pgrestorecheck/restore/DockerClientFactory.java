package pl.coderion.pgrestorecheck.restore;

import java.time.Duration;

import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.core.DefaultDockerClientConfig;
import com.github.dockerjava.core.DockerClientConfig;
import com.github.dockerjava.core.DockerClientImpl;
import com.github.dockerjava.httpclient5.ApacheDockerHttpClient;

import pl.coderion.pgrestorecheck.config.RestoreCheckProperties;

/**
 * Builds the docker-java client from {@code DOCKER_HOST} (or {@code pg-restore-check.docker.host}).
 */
public final class DockerClientFactory {

    private DockerClientFactory() {}

    public static DockerClient create(RestoreCheckProperties props) {
        DefaultDockerClientConfig.Builder builder =
                DefaultDockerClientConfig.createDefaultConfigBuilder();
        if (props.docker().host() != null && !props.docker().host().isBlank()) {
            builder.withDockerHost(props.docker().host());
        }
        DockerClientConfig config = builder.build();
        var http =
                new ApacheDockerHttpClient.Builder()
                        .dockerHost(config.getDockerHost())
                        .sslConfig(config.getSSLConfig())
                        .connectionTimeout(Duration.ofSeconds(30))
                        .build();
        return DockerClientImpl.getInstance(config, http);
    }
}
