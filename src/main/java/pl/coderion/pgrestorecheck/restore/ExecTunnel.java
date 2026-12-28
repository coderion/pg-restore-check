package pl.coderion.pgrestorecheck.restore;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.api.async.ResultCallback;
import com.github.dockerjava.api.model.Frame;
import com.github.dockerjava.api.model.StreamType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * A local TCP port that leads to Postgres inside a container without any network: every accepted
 * connection is piped through its own {@code docker exec}.
 */
final class ExecTunnel implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(ExecTunnel.class);

    // bash opens the connection itself, so the image needs no extra program such as socat. dd, not
    // cat: the cat of BusyBox (Alpine images) passes nothing on when it reads from a socket
    private static final String PIPE =
            """
            exec 3<>/dev/tcp/127.0.0.1/5432 || exit 1
            dd bs=65536 <&0 >&3 2>/dev/null &
            dd bs=65536 <&3 2>/dev/null
            kill $! 2>/dev/null
            """;

    private final DockerClient docker;
    private final String containerId;
    private final ServerSocket server;
    private final Set<Closeable> open = ConcurrentHashMap.newKeySet();

    private ExecTunnel(DockerClient docker, String containerId, ServerSocket server) {
        this.docker = docker;
        this.containerId = containerId;
        this.server = server;
    }

    static ExecTunnel open(DockerClient docker, String containerId) throws IOException {
        var server = new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"));
        var tunnel = new ExecTunnel(docker, containerId, server);
        Thread.ofVirtual().name("exec-tunnel").start(tunnel::accept);
        return tunnel;
    }

    int port() {
        return server.getLocalPort();
    }

    private void accept() {
        while (!server.isClosed()) {
            try {
                Socket socket = server.accept();
                open.add(socket);
                Thread.ofVirtual().name("exec-tunnel-connection").start(() -> pipe(socket));
            } catch (IOException e) {
                if (!server.isClosed()) {
                    log.warn("The tunnel to the database stopped accepting: {}", e.getMessage());
                }
                return;
            }
        }
    }

    private void pipe(Socket socket) {
        try {
            InputStream in = socket.getInputStream();
            OutputStream out = socket.getOutputStream();
            String execId =
                    docker.execCreateCmd(containerId)
                            .withUser("postgres")
                            .withAttachStdin(true)
                            .withAttachStdout(true)
                            .withAttachStderr(true)
                            .withCmd("bash", "-c", PIPE)
                            .exec()
                            .getId();
            var callback =
                    new ResultCallback.Adapter<Frame>() {
                        @Override
                        public void onNext(Frame frame) {
                            if (frame.getStreamType() == StreamType.STDERR) {
                                log.debug("Tunnel: {}", new String(frame.getPayload()).strip());
                                return;
                            }
                            try {
                                out.write(frame.getPayload());
                                out.flush();
                            } catch (IOException e) {
                                closeQuietly(socket);
                            }
                        }

                        @Override
                        public void onComplete() {
                            closeQuietly(socket);
                            super.onComplete();
                        }

                        @Override
                        public void onError(Throwable failure) {
                            log.debug("Tunnel connection ended: {}", failure.getMessage());
                            closeQuietly(socket);
                            super.onError(failure);
                        }
                    };
            open.add(callback);
            docker.execStartCmd(execId).withStdIn(in).exec(callback);
        } catch (RuntimeException | IOException e) {
            log.warn("Could not reach the database through docker exec: {}", e.getMessage());
            closeQuietly(socket);
        }
    }

    private static void closeQuietly(Closeable closeable) {
        try {
            closeable.close();
        } catch (IOException e) {
            log.debug("Closing the tunnel: {}", e.getMessage());
        }
    }

    @Override
    public void close() {
        closeQuietly(server);
        open.forEach(ExecTunnel::closeQuietly);
        open.clear();
    }
}
