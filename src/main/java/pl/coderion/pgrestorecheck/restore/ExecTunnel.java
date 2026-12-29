package pl.coderion.pgrestorecheck.restore;

import java.io.Closeable;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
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
    // cat: the cat of BusyBox (Alpine images) passes nothing on when it reads from a socket.
    // The script waits for the dd it kills: an orphan goes to PID 1 of the container, which is the
    // postmaster, and it takes the death of an unknown child for a crash and restarts the server
    private static final String PIPE =
            """
            exec 3<>/dev/tcp/127.0.0.1/5432 || exit 1
            dd bs=65536 <&0 >&3 2>/dev/null &
            dd bs=65536 <&3 2>/dev/null
            status=$?
            kill $! 2>/dev/null
            wait $! 2>/dev/null
            exit $status
            """;

    private final DockerClient docker;
    private final String containerId;
    private final ServerSocket server;
    private final Set<Closeable> open = ConcurrentHashMap.newKeySet();
    private boolean closed;
    private Thread acceptor;

    private ExecTunnel(DockerClient docker, String containerId, ServerSocket server) {
        this.docker = docker;
        this.containerId = containerId;
        this.server = server;
    }

    static ExecTunnel open(DockerClient docker, String containerId) throws IOException {
        var server = new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"));
        var tunnel = new ExecTunnel(docker, containerId, server);
        tunnel.acceptor = Thread.ofVirtual().name("exec-tunnel").start(tunnel::accept);
        return tunnel;
    }

    int port() {
        return server.getLocalPort();
    }

    private void accept() {
        while (!server.isClosed()) {
            try {
                Socket socket = server.accept();
                if (track(socket)) {
                    Thread.ofVirtual().name("exec-tunnel-connection").start(() -> pipe(socket));
                }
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
            InputStream in = endingWhenClosed(socket);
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
                                log.warn(
                                        "Tunnel to the database: {}",
                                        new String(frame.getPayload(), StandardCharsets.UTF_8)
                                                .strip());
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
                        public void onStart(Closeable stream) {
                            super.onStart(stream);
                            // the tunnel may have been closed while the exec was starting
                            if (socket.isClosed()) {
                                closeQuietly(this);
                            }
                        }

                        @Override
                        public void onComplete() {
                            closeQuietly(socket);
                            open.remove(socket);
                            open.remove(this);
                            super.onComplete();
                        }

                        @Override
                        public void onError(Throwable failure) {
                            // not super.onError: it logs a stack trace at ERROR, also when a
                            // connection merely ends while the other side is still being read
                            log.debug("Tunnel connection ended: {}", failure.getMessage());
                            closeQuietly(socket);
                            open.remove(socket);
                            open.remove(this);
                            closeQuietly(this);
                        }
                    };
            if (track(callback)) {
                docker.execStartCmd(execId).withStdIn(in).exec(callback);
            }
        } catch (RuntimeException | IOException e) {
            log.warn("Could not reach the database through docker exec: {}", e.getMessage());
            closeQuietly(socket);
        }
    }

    /** Registers something to close with the tunnel; after that, closes it at once instead. */
    private synchronized boolean track(Closeable closeable) {
        if (closed) {
            closeQuietly(closeable);
            return false;
        }
        open.add(closeable);
        return true;
    }

    /**
     * The input of the socket, which ends instead of failing once the socket is closed: docker-java
     * reads it on a thread of its own, where an exception would only print a stack trace.
     */
    static InputStream endingWhenClosed(Socket socket) throws IOException {
        return new FilterInputStream(socket.getInputStream()) {
            @Override
            public int read() throws IOException {
                byte[] one = new byte[1];
                return read(one, 0, 1) < 0 ? -1 : one[0] & 0xff;
            }

            @Override
            public int read(byte[] buffer, int offset, int length) throws IOException {
                try {
                    return super.read(buffer, offset, length);
                } catch (IOException e) {
                    if (socket.isClosed()) {
                        return -1;
                    }
                    throw e;
                }
            }
        };
    }

    private static void closeQuietly(Closeable closeable) {
        try {
            closeable.close();
        } catch (IOException e) {
            log.debug("Closing the tunnel: {}", e.getMessage());
        }
    }

    /** Returns once nothing listens on the port any more. */
    @Override
    public void close() {
        closeAll();
        // A server socket that is closed while a thread waits in accept() is released only when
        // that thread leaves accept(). Waited for outside the lock, which track() needs.
        // An interrupt does not cut the wait short, it is passed on to the caller afterwards
        boolean interrupted = false;
        while (true) {
            try {
                acceptor.join();
                break;
            } catch (InterruptedException e) {
                interrupted = true;
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    /** Whether the thread that accepts connections is still running. */
    boolean accepting() {
        return acceptor.isAlive();
    }

    private synchronized void closeAll() {
        closed = true;
        closeQuietly(server);
        open.forEach(ExecTunnel::closeQuietly);
        open.clear();
    }
}
