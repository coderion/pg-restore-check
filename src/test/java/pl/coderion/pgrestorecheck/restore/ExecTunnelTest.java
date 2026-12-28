package pl.coderion.pgrestorecheck.restore;

import java.io.IOException;
import java.net.Socket;

import com.github.dockerjava.api.DockerClient;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ExecTunnelTest {

    @Test
    void aFailingExecClosesTheConnectionInsteadOfLeavingItHanging() throws Exception {
        DockerClient docker = mock(DockerClient.class);
        when(docker.execCreateCmd("id")).thenThrow(new IllegalStateException("no such container"));

        try (var tunnel = ExecTunnel.open(docker, "id");
                var client = new Socket("127.0.0.1", tunnel.port())) {
            client.setSoTimeout(5_000);

            assertThat(client.getInputStream().read()).isEqualTo(-1);
        }
    }

    @Test
    void nothingListensAfterClose() throws Exception {
        var tunnel = ExecTunnel.open(mock(DockerClient.class), "id");
        int port = tunnel.port();

        tunnel.close();

        assertThatThrownBy(() -> new Socket("127.0.0.1", port)).isInstanceOf(IOException.class);
    }
}
