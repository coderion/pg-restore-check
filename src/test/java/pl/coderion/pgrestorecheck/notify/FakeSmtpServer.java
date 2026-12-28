package pl.coderion.pgrestorecheck.notify;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/** Just enough SMTP, without TLS or login, to receive what the tool sends. */
public final class FakeSmtpServer implements AutoCloseable {

    private final ServerSocket server;
    private final boolean rejectRecipients;
    private final List<String> recipients = new CopyOnWriteArrayList<>();
    private final List<String> messages = new CopyOnWriteArrayList<>();

    public FakeSmtpServer(boolean rejectRecipients) throws IOException {
        this.rejectRecipients = rejectRecipients;
        this.server = new ServerSocket(0, 10, InetAddress.getLoopbackAddress());
        Thread.ofVirtual().start(this::serve);
    }

    public int port() {
        return server.getLocalPort();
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
            if (line.startsWith("RCPT")) {
                if (rejectRecipients) {
                    reply(out, "550 no such user");
                } else {
                    recipients.add(line.substring(line.indexOf('<') + 1, line.indexOf('>')));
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
