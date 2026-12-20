package pl.coderion.pgrestorecheck.source;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.Map;
import java.util.function.Predicate;

import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.core.sync.ResponseTransformer;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3ClientBuilder;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;
import software.amazon.awssdk.services.s3.model.S3Object;

import pl.coderion.pgrestorecheck.config.RestoreCheckProperties.Source;
import pl.coderion.pgrestorecheck.util.TempFiles;

/**
 * Newest object under a bucket prefix whose file name matches a glob/regex. Credentials come from
 * the standard AWS provider chain (environment variables, profile, instance role, ...). {@code
 * endpoint} allows S3-compatible stores such as MinIO.
 */
public final class S3BackupSource implements BackupSource {

    private final Source cfg;
    private final Path workDir;
    private final S3Client client;

    public S3BackupSource(Source cfg, Path workDir) {
        this(cfg, workDir, buildClient(cfg));
    }

    S3BackupSource(Source cfg, Path workDir, S3Client client) {
        this.cfg = cfg;
        this.workDir = workDir;
        this.client = client;
    }

    private static S3Client buildClient(Source cfg) {
        S3ClientBuilder b = S3Client.builder().forcePathStyle(cfg.pathStyleAccess());
        if (cfg.region() != null && !cfg.region().isBlank()) {
            b.region(Region.of(cfg.region()));
        } else if (cfg.endpoint() != null) {
            b.region(Region.US_EAST_1);
        }
        if (cfg.endpoint() != null) {
            b.endpointOverride(cfg.endpoint());
        }
        return b.build();
    }

    @Override
    public String type() {
        return "s3";
    }

    @Override
    public BackupHandle fetch() {
        Predicate<String> matcher = NameMatcher.of(cfg.pattern());
        String prefix = cfg.prefix() == null ? "" : cfg.prefix();
        String suffix = cfg.checksumSuffix();
        S3Object newest;
        try {
            newest =
                    client
                            .listObjectsV2Paginator(b -> b.bucket(cfg.bucket()).prefix(prefix))
                            .contents()
                            .stream()
                            .filter(o -> !o.key().endsWith("/"))
                            .filter(o ->
                                    matcher.test(o.key().substring(o.key().lastIndexOf('/') + 1)))
                            .filter(o ->
                                    suffix == null || suffix.isBlank() || !o.key().endsWith(suffix))
                            .max(
                                    Comparator.comparing(S3Object::lastModified)
                                            .thenComparing(S3Object::key))
                            .orElseThrow(() ->
                                    new BackupSourceException(
                                            "No object matching '"
                                                    + cfg.pattern()
                                                    + "' found in s3://"
                                                    + cfg.bucket()
                                                    + "/"
                                                    + prefix));
        } catch (S3Exception e) {
            throw new BackupSourceException(
                    "Cannot list s3://"
                            + cfg.bucket()
                            + "/"
                            + prefix
                            + ": "
                            + e.awsErrorDetails().errorCode()
                            + " (HTTP "
                            + e.statusCode()
                            + ")",
                    e);
        } catch (SdkException e) {
            throw new BackupSourceException(
                    "Cannot list s3://"
                            + cfg.bucket()
                            + "/"
                            + prefix
                            + ": "
                            + e.getClass().getSimpleName(),
                    e);
        }

        Path dir = null;
        try {
            dir = TempFiles.createPrivateDir(workDir);
            Path file = dir.resolve("backup.dump");
            client.getObject(
                    GetObjectRequest.builder().bucket(cfg.bucket()).key(newest.key()).build(),
                    ResponseTransformer.toFile(file));
            TempFiles.restrictToOwner(file);
            String key = newest.key();
            String expected =
                    ChecksumVerifier.resolveExpected(
                            cfg,
                            sfx ->
                                    client.getObjectAsBytes(
                                                    b -> b.bucket(cfg.bucket()).key(key + sfx))
                                            .asString(StandardCharsets.UTF_8),
                            Map.of());
            return new BackupHandle(
                    file,
                    new BackupMetadata(
                            key.substring(key.lastIndexOf('/') + 1),
                            newest.size(),
                            newest.lastModified(),
                            expected),
                    dir);
        } catch (IOException | SdkException | BackupSourceException e) {
            TempFiles.deleteQuietly(dir);
            if (e instanceof BackupSourceException bse) {
                throw bse;
            }
            throw new BackupSourceException(
                    "Cannot download s3://"
                            + cfg.bucket()
                            + "/"
                            + newest.key()
                            + ": "
                            + e.getClass().getSimpleName(),
                    e);
        }
    }
}
