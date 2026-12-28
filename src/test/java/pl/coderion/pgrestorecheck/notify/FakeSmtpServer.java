package pl.coderion.pgrestorecheck.notify;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Predicate;

/** Just enough SMTP, without TLS, to receive what the tool sends. */
public final class FakeSmtpServer implements AutoCloseable {

    private final ServerSocket server;
    private final Predicate<String> rejected;
    private final String password;
    private final List<String> logins = new CopyOnWriteArrayList<>();
    private final List<String> recipients = new CopyOnWriteArrayList<>();
    private final List<String> messages = new CopyOnWriteArrayList<>();

    public FakeSmtpServer(boolean rejectRecipients) throws IOException {
        this(address -> rejectRecipients, null);
    }

    /**
     * @param rejected which recipients get a 550
     * @param password the only one {@code AUTH PLAIN} accepts; {@code null}: no login offered
     */
    public FakeSmtpServer(Predicate<String> rejected, String password) throws IOException {
        this.rejected = rejected;
        this.password = password;
        this.server = new ServerSocket(0, 10, InetAddress.getLoopbackAddress());
        Thread.ofVirtual().start(this::serve);
    }

    public int port() {
        return server.getLocalPort();
    }

    /** {@code user:password} of every login attempt. */
    public List<String> logins() {
        return logins;
    }

    public List<String> recipients() {
        return recipients;
    }

    /** Headers and body of every accepted message. */
    public List<String> messages() {
        return messages;
    }

    private void serve() {
        while (!server.isClosed()) {
            try (Socket socket = server.accept()) {
                talk(socket);
            } catch (IOException e) {
                // closed
            }
        }
    }

    private void talk(Socket socket) throws IOException {
        var in =
                new BufferedReader(
                        new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
        var out = new PrintWriter(socket.getOutputStream(), false, StandardCharsets.UTF_8);
        reply(out, "220 fake");
        String line;
        while ((line = in.readLine()) != null) {
            if (password != null && line.startsWith("EHLO")) {
                reply(out, "250-fake\r\n250 AUTH PLAIN");
            } else if (line.startsWith("AUTH PLAIN")) {
                String encoded = line.substring("AUTH PLAIN".length()).strip();
                if (encoded.isEmpty()) {
                    reply(out, "334 ");
                    encoded = in.readLine();
                }
                // authorization id, user, password, separated by NUL
                String[] parts =
                        new String(Base64.getDecoder().decode(encoded), StandardCharsets.UTF_8)
                                .split("\0");
                logins.add(parts[parts.length - 2] + ":" + parts[parts.length - 1]);
                reply(
                        out,
                        parts[parts.length - 1].equals(password)
                                ? "235 welcome"
                                : "535 authentication failed");
            } else if (line.startsWith("RCPT")) {
                String address = line.substring(line.indexOf('<') + 1, line.indexOf('>'));
                if (rejected.test(address)) {
                    reply(out, "550 no such user");
                } else {
                    recipients.add(address);
                    reply(out, "250 ok");
                }
            } else if (line.equals("DATA")) {
                reply(out, "354 go on");
                var message = new StringBuilder();
                while ((line = in.readLine()) != null && !line.equals(".")) {
                    message.append(line).append('\n');
                }
                messages.add(message.toString());
                reply(out, "250 ok");
            } else if (line.equals("QUIT")) {
                reply(out, "221 bye");
                return;
            } else {
                reply(out, "250 ok");
            }
        }
    }

    private static void reply(PrintWriter out, String text) {
        out.print(text + "\r\n");
        out.flush();
    }

    @Override
    public void close() throws IOException {
        server.close();
    }
}
