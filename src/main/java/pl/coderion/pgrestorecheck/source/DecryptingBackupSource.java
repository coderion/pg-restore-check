package pl.coderion.pgrestorecheck.source;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import pl.coderion.pgrestorecheck.config.RestoreCheckProperties.Decryption;
import pl.coderion.pgrestorecheck.util.TempFiles;

/**
 * Wraps another {@link BackupSource} and decrypts the backup it returns with the {@code age}
 * command line tool, so that the rest of the application sees a plain dump.
 *
 * <p>The identity (private key) is read from an environment variable: it is either the path of an
 * identity file or the key itself, which is handed to {@code age} on standard input. Neither the
 * key nor its location is ever logged or put in an error message, and the child process gets a
 * minimal environment.
 *
 * <p>The checksum configured for the source belongs to the stored (encrypted) file, so it is
 * verified here, before decryption.
 */
public class DecryptingBackupSource implements BackupSource {

    private static final Logger log = LoggerFactory.getLogger(DecryptingBackupSource.class);
    private static final int MAX_ERROR_CHARS = 500;

    private final BackupSource delegate;
    private final Decryption config;
    private final Path workDir;
    private final Function<String, String> env;

    public DecryptingBackupSource(BackupSource delegate, Decryption config, Path workDir) {
        this(delegate, config, workDir, System::getenv);
    }

    DecryptingBackupSource(
            BackupSource delegate, Decryption config, Path workDir, Function<String, String> env) {
        this.delegate = delegate;
        this.config = config;
        this.workDir = workDir;
        this.env = env;
    }

    @Override
    public String type() {
        return delegate.type();
    }

    @Override
    public BackupHandle fetch() {
        // Resolve the key first: a missing variable should not cost a multi-gigabyte download.
        Identity identity = resolveIdentity();
        BackupHandle encrypted = delegate.fetch();
        Path dir = null;
        try {
            BackupMetadata md = encrypted.metadata();
            verifyChecksum(encrypted.file(), md.expectedSha256());
            dir = TempFiles.createPrivateDir(workDir);
            Path plain = dir.resolve("decrypted.dump");
            decrypt(identity, encrypted.file(), plain, dir);
            TempFiles.restrictToOwner(plain);
            log.info("Backup {} decrypted with age", md.name());
            // the checksum was verified against the encrypted file, so it is not carried over
            var decryptedMeta =
                    new BackupMetadata(md.name(), md.sizeBytes(), md.lastModified(), null);
            return new BackupHandle(plain, decryptedMeta, dir, encrypted::close);
        } catch (IOException | RuntimeException e) {
            TempFiles.deleteQuietly(dir);
            encrypted.close();
            if (e instanceof BackupSourceException bse) {
                throw bse;
            }
            throw new BackupSourceException("Backup could not be decrypted: " + e.getMessage(), e);
        }
    }

    private record Identity(String filePath, String keyText) {}

    private Identity resolveIdentity() {
        if (config.identityFileFromEnv() != null && !config.identityFileFromEnv().isBlank()) {
            String name = config.identityFileFromEnv();
            String value = env.apply(name);
            if (value == null || value.isBlank()) {
                throw new BackupSourceException(
                        "Environment variable "
                                + name
                                + " (source.decryption.identity-file-from-env) is not set");
            }
            if (!Files.isRegularFile(Path.of(value))) {
                throw new BackupSourceException(
                        "The age identity file named by environment variable "
                                + name
                                + " does not exist or is not a regular file");
            }
            return new Identity(value, null);
        }
        String name = config.identityFromEnv();
        String value = name == null ? null : env.apply(name);
        if (value == null || value.isBlank()) {
            throw new BackupSourceException(
                    "Environment variable "
                            + name
                            + " (source.decryption.identity-from-env) is not set");
        }
        return new Identity(null, value.strip() + "\n");
    }

    private static void verifyChecksum(Path encryptedFile, String expected) throws IOException {
        if (expected == null) {
            return;
        }
        String actual = ChecksumVerifier.sha256(encryptedFile);
        if (!actual.equalsIgnoreCase(expected)) {
            throw new BackupSourceException(
                    "Checksum mismatch: SHA-256 of the encrypted backup is "
                            + actual
                            + ", expected "
                            + expected);
        }
    }

    private void decrypt(Identity identity, Path encrypted, Path plain, Path dir)
            throws IOException {
        List<String> cmd = new ArrayList<>();
        cmd.add(config.command());
        cmd.add("-d");
        cmd.add("-i");
        cmd.add(identity.filePath() != null ? identity.filePath() : "-");
        cmd.add("-o");
        cmd.add(plain.toString());
        cmd.add(encrypted.toString());

        Path errLog = dir.resolve("age.stderr");
        ProcessBuilder pb = new ProcessBuilder(cmd);
        minimalEnvironment(pb.environment());
        pb.redirectErrorStream(true);
        pb.redirectOutput(errLog.toFile());

        Process process;
        try {
            process = pb.start();
        } catch (IOException e) {
            throw new BackupSourceException(
                    "Could not run the age executable '"
                            + config.command()
                            + "'. Install age (https://github.com/FiloSottile/age) or set"
                            + " source.decryption.command",
                    e);
        }
        try {
            try (var stdin = process.getOutputStream()) {
                if (identity.keyText() != null) {
                    stdin.write(identity.keyText().getBytes(StandardCharsets.UTF_8));
                }
            } catch (IOException e) {
                // age may exit before reading its input (for example a missing input file); the
                // exit code and stderr below describe the real problem
            }
            if (!process.waitFor(config.timeout().toMillis(), TimeUnit.MILLISECONDS)) {
                process.destroyForcibly();
                throw new BackupSourceException(
                        "Decryption did not finish within " + config.timeout());
            }
            if (process.exitValue() != 0) {
                Files.deleteIfExists(plain);
                throw new BackupSourceException(
                        "Decryption failed (age exit code "
                                + process.exitValue()
                                + "): "
                                + readError(errLog, identity));
            }
        } catch (InterruptedException e) {
            process.destroyForcibly();
            Thread.currentThread().interrupt();
            throw new BackupSourceException("Decryption was interrupted", e);
        }
    }

    /** age needs nothing from the environment; do not hand it the other secrets of this process. */
    private static void minimalEnvironment(Map<String, String> childEnv) {
        String path = System.getenv("PATH");
        String systemRoot = System.getenv("SystemRoot");
        childEnv.clear();
        if (path != null) {
            childEnv.put("PATH", path);
        }
        if (systemRoot != null) {
            childEnv.put("SystemRoot", systemRoot);
        }
    }

    private static String readError(Path errLog, Identity identity) {
        String text;
        try {
            text = Files.readString(errLog, StandardCharsets.UTF_8);
        } catch (IOException e) {
            return "no details available";
        }
        if (identity.keyText() != null) {
            text = text.replace(identity.keyText().strip(), "***");
        }
        StringBuilder sb = new StringBuilder();
        for (String line : text.split("\\R")) {
            // age adds a line asking to report "unexpected or unhelpful errors"; it is just noise
            if (line.isBlank() || line.startsWith("age: report ")) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append("; ");
            }
            sb.append(line.strip());
        }
        if (sb.isEmpty()) {
            return "no details available";
        }
        return sb.length() > MAX_ERROR_CHARS
                ? sb.substring(0, MAX_ERROR_CHARS) + "…"
                : sb.toString();
    }
}
