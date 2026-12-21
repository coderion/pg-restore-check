package pl.coderion.pgrestorecheck.source;

import java.nio.file.Path;

import pl.coderion.pgrestorecheck.config.RestoreCheckProperties;

/** Creates the {@link BackupSource} selected in the configuration. */
public class BackupSourceFactory {

    private final RestoreCheckProperties props;
    private final Path workDir;

    public BackupSourceFactory(RestoreCheckProperties props) {
        this.props = props;
        this.workDir =
                props.docker().workDir() != null
                        ? props.docker().workDir()
                        : Path.of(System.getProperty("java.io.tmpdir"));
    }

    public Path workDir() {
        return workDir;
    }

    public BackupSource create() {
        var source = props.source();
        return switch (source.type()) {
            case LOCAL -> new LocalBackupSource(source);
            case S3 -> new S3BackupSource(source, workDir);
            case HTTP -> new HttpBackupSource(source, workDir);
            case SFTP -> new SftpBackupSource(source, workDir);
        };
    }
}
