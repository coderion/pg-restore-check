package pl.coderion.pgrestorecheck.source;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.SocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.PublicKey;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Predicate;

import org.apache.sshd.client.SshClient;
import org.apache.sshd.client.config.hosts.HostConfigEntryResolver;
import org.apache.sshd.client.keyverifier.AcceptAllServerKeyVerifier;
import org.apache.sshd.client.keyverifier.KnownHostsServerKeyVerifier;
import org.apache.sshd.client.keyverifier.RejectAllServerKeyVerifier;
import org.apache.sshd.client.keyverifier.ServerKeyVerifier;
import org.apache.sshd.client.session.ClientSession;
import org.apache.sshd.common.SshConstants;
import org.apache.sshd.common.SshException;
import org.apache.sshd.common.config.keys.FilePasswordProvider;
import org.apache.sshd.common.config.keys.KeyUtils;
import org.apache.sshd.common.keyprovider.FileKeyPairProvider;
import org.apache.sshd.core.CoreModuleProperties;
import org.apache.sshd.sftp.client.SftpClient;
import org.apache.sshd.sftp.client.SftpClient.DirEntry;
import org.apache.sshd.sftp.client.SftpClientFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import pl.coderion.pgrestorecheck.config.RestoreCheckProperties.Source;
import pl.coderion.pgrestorecheck.util.TempFiles;

/**
 * Newest file in a remote directory (over SFTP) whose name matches a glob/regex. The server's host
 * key is verified against a {@code known_hosts} file; an unknown or changed key is rejected unless
 * {@code insecure-skip-host-key-check} is set. The private key (or password) is read from the
 * environment variables named in the configuration and is never logged.
 */
public final class SftpBackupSource implements BackupSource {

    private static final Logger log = LoggerFactory.getLogger(SftpBackupSource.class);
    private static final int MAX_SIDECAR_BYTES = 1 << 20;

    private final Source cfg;
    private final Path workDir;
    private final Function<String, String> env;

    public SftpBackupSource(Source cfg, Path workDir) {
        this(cfg, workDir, System::getenv);
    }

    SftpBackupSource(Source cfg, Path workDir, Function<String, String> env) {
        this.env = env;
        this.cfg = cfg;
        this.workDir = workDir;
    }

    @Override
    public String type() {
        return "sftp";
    }

    @Override
    public BackupHandle fetch() {
        int attempt = 0;
        while (true) {
            try {
                return fetchOnce();
            } catch (IOException e) {
                attempt++;
                if (attempt > cfg.maxRetries()) {
                    throw new BackupSourceException(
                            "SFTP download from "
                                    + cfg.host()
                                    + " failed: "
                                    + e.getClass().getSimpleName()
                                    + ": "
                                    + e.getMessage(),
                            e);
                }
                log.warn(
                        "SFTP attempt {} failed ({}: {}); retrying",
                        attempt,
                        e.getClass().getSimpleName(),
                        e.getMessage());
                pause(Duration.ofSeconds(Math.min(attempt * 2L, 10)));
            }
        }
    }

    private BackupHandle fetchOnce() throws IOException {
        RecordingVerifier verifier = new RecordingVerifier(hostKeyVerifier());
        SshClient client = SshClient.setUpDefaultClient();
        client.setServerKeyVerifier(verifier);
        client.setHostConfigEntryResolver(HostConfigEntryResolver.EMPTY);
        CoreModuleProperties.IDLE_TIMEOUT.set(client, cfg.responseTimeout());
        client.start();
        Path dir = null;
        try (ClientSession session = openSession(client, verifier)) {
            try (SftpClient sftp = SftpClientFactory.instance().createSftpClient(session)) {
                DirEntry newest = newest(sftp);
                long size = newest.getAttributes().getSize();
                if (size > cfg.maxSize().toBytes()) {
                    throw new BackupSourceException(
                            "Backup "
                                    + newest.getFilename()
                                    + " is "
                                    + size
                                    + " bytes, larger than max-size ("
                                    + cfg.maxSize().toBytes()
                                    + ")");
                }
                String remote = remotePath(newest.getFilename());
                dir = TempFiles.createPrivateDir(workDir);
                Path file = dir.resolve("backup.dump");
                download(sftp, remote, file);
                TempFiles.restrictToOwner(file);
                String expected =
                        ChecksumVerifier.resolveExpected(
                                cfg, sfx -> readText(sftp, remote + sfx), Map.of());
                var modified = newest.getAttributes().getModifyTime();
                return new BackupHandle(
                        file,
                        new BackupMetadata(
                                newest.getFilename(),
                                size,
                                modified == null ? null : Instant.ofEpochMilli(modified.toMillis()),
                                expected),
                        dir);
            }
        } catch (IOException | RuntimeException e) {
            TempFiles.deleteQuietly(dir);
            throw e;
        } finally {
            client.stop();
        }
    }

    private ClientSession openSession(SshClient client, RecordingVerifier verifier)
            throws IOException {
        ClientSession session =
                client.connect(cfg.username(), cfg.host(), cfg.port())
                        .verify(cfg.connectTimeout())
                        .getSession();
        try {
            addIdentities(session);
            session.auth().verify(cfg.responseTimeout());
            return session;
        } catch (SshException e) {
            session.close(true);
            if (verifier.rejectedFingerprint != null) {
                throw new BackupSourceException(
                        "SFTP host key of "
                                + cfg.host()
                                + " ("
                                + verifier.rejectedFingerprint
                                + ") is not trusted: it is missing from, or differs from, "
                                + cfg.knownHostsFile());
            }
            if (e.getDisconnectCode()
                    == SshConstants.SSH2_DISCONNECT_NO_MORE_AUTH_METHODS_AVAILABLE) {
                throw new BackupSourceException(
                        "SFTP authentication failed for user '"
                                + cfg.username()
                                + "' on "
                                + cfg.host());
            }
            throw e;
        } catch (IOException | RuntimeException e) {
            session.close(true);
            throw e;
        }
    }

    private void addIdentities(ClientSession session) throws IOException {
        String keyFile = env(cfg.privateKeyFileFromEnv());
        if (keyFile != null) {
            Path path = Path.of(keyFile);
            if (!Files.isReadable(path)) {
                throw new BackupSourceException(
                        "SFTP private key file named by "
                                + cfg.privateKeyFileFromEnv()
                                + " is not readable: "
                                + path);
            }
            FileKeyPairProvider provider = new FileKeyPairProvider(path);
            String passphrase = env(cfg.privateKeyPassphraseFromEnv());
            if (passphrase != null) {
                provider.setPasswordFinder(FilePasswordProvider.of(passphrase));
            }
            try {
                int loaded = 0;
                for (KeyPair pair : provider.loadKeys(session)) {
                    session.addPublicKeyIdentity(pair);
                    loaded++;
                }
                if (loaded == 0) {
                    throw new BackupSourceException(
                            "No usable private key found in the file named by "
                                    + cfg.privateKeyFileFromEnv());
                }
            } catch (BackupSourceException e) {
                throw e;
            } catch (RuntimeException e) {
                throw new BackupSourceException(
                        "Cannot read the SFTP private key named by "
                                + cfg.privateKeyFileFromEnv()
                                + " (wrong or missing passphrase?)",
                        e);
            }
        }
        String password = env(cfg.passwordFromEnv());
        if (password != null) {
            session.addPasswordIdentity(password);
        }
        if (keyFile == null && password == null) {
            throw new BackupSourceException(
                    "No SFTP credentials: the environment variables named by"
                            + " private-key-file-from-env / password-from-env are not set");
        }
    }

    private DirEntry newest(SftpClient sftp) throws IOException {
        Predicate<String> matcher = NameMatcher.of(cfg.pattern());
        String suffix = cfg.checksumSuffix();
        DirEntry best = null;
        for (DirEntry entry : sftp.readDir(cfg.remoteDir())) {
            String name = entry.getFilename();
            if (!entry.getAttributes().isRegularFile() || !matcher.test(name)) {
                continue;
            }
            if (suffix != null && !suffix.isBlank() && name.endsWith(suffix)) {
                continue;
            }
            if (best == null || NEWEST_FIRST.compare(entry, best) > 0) {
                best = entry;
            }
        }
        if (best == null) {
            throw new BackupSourceException(
                    "No file matching '"
                            + cfg.pattern()
                            + "' found in sftp://"
                            + cfg.host()
                            + cfg.remoteDir());
        }
        return best;
    }

    private static final Comparator<DirEntry> NEWEST_FIRST =
            Comparator.comparingLong((DirEntry e) -> mtime(e)).thenComparing(DirEntry::getFilename);

    private static long mtime(DirEntry e) {
        var t = e.getAttributes().getModifyTime();
        return t == null ? 0 : t.toMillis();
    }

    private void download(SftpClient sftp, String remote, Path target) throws IOException {
        long maxSize = cfg.maxSize().toBytes();
        long deadline = System.nanoTime() + cfg.downloadTimeout().toNanos();
        long written = 0;
        byte[] buf = new byte[1 << 16];
        try (InputStream in = sftp.read(remote);
                OutputStream out = Files.newOutputStream(target)) {
            int n;
            while ((n = in.read(buf)) > 0) {
                written += n;
                if (written > maxSize) {
                    throw new BackupSourceException(
                            "Backup exceeds max-size (" + maxSize + " bytes), download aborted");
                }
                if (System.nanoTime() > deadline) {
                    throw new IOException(
                            "download-timeout (" + cfg.downloadTimeout() + ") exceeded");
                }
                out.write(buf, 0, n);
            }
        }
    }

    private static String readText(SftpClient sftp, String remote) throws IOException {
        try (InputStream in = sftp.read(remote)) {
            return new String(in.readNBytes(MAX_SIDECAR_BYTES), StandardCharsets.UTF_8);
        }
    }

    private String remotePath(String name) {
        String dir = cfg.remoteDir();
        return dir.endsWith("/") ? dir + name : dir + "/" + name;
    }

    private ServerKeyVerifier hostKeyVerifier() {
        if (cfg.insecureSkipHostKeyCheck()) {
            log.warn(
                    "SFTP host key verification is DISABLED (insecure-skip-host-key-check), the"
                            + " connection to {} can be intercepted",
                    cfg.host());
            return AcceptAllServerKeyVerifier.INSTANCE;
        }
        Path known = cfg.knownHostsFile();
        if (known == null || !Files.isRegularFile(known)) {
            throw new BackupSourceException("SFTP known-hosts-file does not exist: " + known);
        }
        return new KnownHostsServerKeyVerifier(RejectAllServerKeyVerifier.INSTANCE, known);
    }

    /** Value of the named environment variable, or {@code null} if no name is configured. */
    private String env(String name) {
        if (name == null || name.isBlank()) {
            return null;
        }
        String value = env.apply(name);
        if (value == null || value.isEmpty()) {
            throw new BackupSourceException("Environment variable " + name + " is not set");
        }
        return value;
    }

    private static void pause(Duration d) {
        try {
            Thread.sleep(d.toMillis());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BackupSourceException("Interrupted while waiting to retry the SFTP download");
        }
    }

    /** Remembers the fingerprint of a rejected host key so the error can name it. */
    private static final class RecordingVerifier implements ServerKeyVerifier {
        private final ServerKeyVerifier delegate;
        private volatile String rejectedFingerprint;

        RecordingVerifier(ServerKeyVerifier delegate) {
            this.delegate = delegate;
        }

        @Override
        public boolean verifyServerKey(
                ClientSession session, SocketAddress remoteAddress, PublicKey serverKey) {
            boolean ok = delegate.verifyServerKey(session, remoteAddress, serverKey);
            if (!ok) {
                rejectedFingerprint = KeyUtils.getFingerPrint(serverKey);
            }
            return ok;
        }
    }
}
