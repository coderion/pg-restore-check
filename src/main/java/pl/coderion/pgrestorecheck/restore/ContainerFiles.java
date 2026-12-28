package pl.coderion.pgrestorecheck.restore;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import com.github.dockerjava.api.DockerClient;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;

/**
 * Copies files into a container through the Docker API, so that the tool and the Docker daemon do
 * not need to see them under the same path. The files are streamed; nothing is staged on disk or
 * held in memory.
 */
final class ContainerFiles {

    private static final int BUFFER = 64 * 1024;

    private ContainerFiles() {}

    /**
     * Copies into a created container.
     *
     * @param files absolute path in the container to a local file, or to a directory whose files
     *     (not subdirectories) are copied into it
     */
    static void copy(DockerClient docker, String containerId, Map<String, Path> files)
            throws IOException, InterruptedException {
        var failure = new AtomicReference<IOException>();
        try (PipedInputStream in = new PipedInputStream(BUFFER)) {
            PipedOutputStream out = new PipedOutputStream(in);
            Thread writer =
                    Thread.ofVirtual()
                            .name("copy-into-container")
                            .start(() -> {
                                try (out) {
                                    writeTar(files, out);
                                } catch (IOException e) {
                                    failure.set(e);
                                }
                            });
            try {
                docker.copyArchiveToContainerCmd(containerId)
                        .withTarInputStream(in)
                        .withRemotePath("/")
                        .exec();
            } catch (RuntimeException e) {
                in.close(); // unblocks the writer
                writer.join();
                throw e;
            }
            writer.join();
        }
        // a truncated archive can be accepted by the daemon, so the writer has the last word
        if (failure.get() != null) {
            throw new IOException(
                    "Could not copy the backup into the container: " + failure.get().getMessage(),
                    failure.get());
        }
    }

    static void writeTar(Map<String, Path> files, OutputStream out) throws IOException {
        try (var tar = new TarArchiveOutputStream(out, "UTF-8")) {
            tar.setBigNumberMode(TarArchiveOutputStream.BIGNUMBER_POSIX);
            tar.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX);
            for (var entry : new LinkedHashMap<>(files).entrySet()) {
                String target = entry.getKey().substring(1);
                Path source = entry.getValue();
                if (Files.isDirectory(source)) {
                    addDirectory(tar, target + "/");
                    try (DirectoryStream<Path> children = Files.newDirectoryStream(source)) {
                        for (Path child : children) {
                            if (Files.isRegularFile(child)) {
                                try {
                                    addFile(tar, target + "/" + child.getFileName(), child);
                                } catch (NoSuchFileException e) {
                                    // removed while copying, for example by WAL archive retention
                                }
                            }
                        }
                    }
                } else {
                    int slash = target.lastIndexOf('/');
                    if (slash > 0) {
                        addDirectory(tar, target.substring(0, slash + 1));
                    }
                    addFile(tar, target, source);
                }
            }
        }
    }

    private static void addDirectory(TarArchiveOutputStream tar, String name) throws IOException {
        var entry = new TarArchiveEntry(name);
        entry.setMode(040755);
        tar.putArchiveEntry(entry);
        tar.closeArchiveEntry();
    }

    private static void addFile(TarArchiveOutputStream tar, String name, Path file)
            throws IOException {
        try (InputStream in = Files.newInputStream(file)) {
            long size = Files.size(file);
            var entry = new TarArchiveEntry(name);
            entry.setMode(0100644);
            entry.setSize(size);
            tar.putArchiveEntry(entry);
            byte[] buffer = new byte[BUFFER];
            long left = size;
            while (left > 0) {
                int read = in.read(buffer, 0, (int) Math.min(buffer.length, left));
                if (read < 0) {
                    throw new IOException(file.getFileName() + " became shorter while copying");
                }
                tar.write(buffer, 0, read);
                left -= read;
            }
            tar.closeArchiveEntry();
        }
    }
}
