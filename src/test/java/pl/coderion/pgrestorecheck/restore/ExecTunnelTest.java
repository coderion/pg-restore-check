package pl.coderion.pgrestorecheck.restore;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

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
    void theInputEndsQuietlyOnceTheSocketIsClosed() throws Exception {
        try (var server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"));
                var client = new Socket("127.0.0.1", server.getLocalPort());
                var accepted = server.accept()) {
            client.getOutputStream().write('a');
            var in = ExecTunnel.endingWhenClosed(accepted);
            assertThat(in.read()).isEqualTo('a');

            accepted.close();

            assertThat(in.read()).isEqualTo(-1);
            assertThat(in.read(new byte[8])).isEqualTo(-1);
        }
    }

    @Test
    void closingEndsAConnectionThatIsStillOpening() throws Exception {
        DockerClient docker = mock(DockerClient.class);
        var reached = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        when(docker.execCreateCmd("id"))
                .thenAnswer(call -> {
                    reached.countDown();
                    release.await();
                    throw new IllegalStateException("container removed");
                });
        var tunnel = ExecTunnel.open(docker, "id");

        try (var client = new Socket("127.0.0.1", tunnel.port())) {
            client.setSoTimeout(5_000);
            assertThat(reached.await(5, TimeUnit.SECONDS)).isTrue();

            tunnel.close();

            assertThat(client.getInputStream().read()).isEqualTo(-1);
        } finally {
            release.countDown();
        }
    }

    @Test
    void nothingListensAfterClose() throws Exception {
        var tunnel = ExecTunnel.open(mock(DockerClient.class), "id");
        int port = tunnel.port();

        tunnel.close();

        assertThat(tunnel.accepting()).isFalse();
        assertThatThrownBy(() -> new Socket("127.0.0.1", port)).isInstanceOf(IOException.class);
    }

    @Test
    void closeWaitsAlsoOnAnInterruptedThreadAndKeepsTheInterrupt() throws Exception {
        // a close that does not wait is often lucky, so one attempt would prove little
        for (int attempt = 0; attempt < 20; attempt++) {
            var tunnel = ExecTunnel.open(mock(DockerClient.class), "id");
            // lets the thread reach accept(), where closing the socket alone does not end it at
            // once
            Thread.sleep(1);
            boolean interrupted;
            boolean accepting;

            Thread.currentThread().interrupt();
            try {
                tunnel.close();
                // read at once: any later step would give the thread time to end by itself
                accepting = tunnel.accepting();
            } finally {
                // also clears the flag, so that it does not reach the next attempt
                interrupted = Thread.interrupted();
            }

            assertThat(interrupted).isTrue();
            assertThat(accepting).isFalse();
        }
    }
}
