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
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;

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

    /** Reading a local file failed, as opposed to sending it to the daemon. */
    static final class SourceException extends IOException {
        SourceException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /**
     * Copies into a created container.
     *
     * @param files absolute path in the container to a local file, or to a directory whose files
     *     (not subdirectories) are copied into it
     * @param inDirectory which file names of a directory are copied
     * @param timeout gives up when the whole copy takes longer
     */
    static void copy(
            DockerClient docker,
            String containerId,
            Map<String, Path> files,
            Predicate<String> inDirectory,
            Duration timeout)
            throws IOException, InterruptedException {
        var failure = new AtomicReference<Throwable>();
        try (PipedInputStream in = new PipedInputStream(BUFFER)) {
            PipedOutputStream out = new PipedOutputStream(in);
            Thread writer =
                    Thread.ofVirtual()
                            .name("copy-into-container")
                            .start(() -> {
                                // the failure is recorded before the pipe is closed, so that it
                                // is known by the time the daemon sees a cut off archive
                                try (out) {
                                    try {
                                        writeTar(files, inDirectory, out);
                                    } catch (Throwable e) {
                                        failure.set(e);
                                    }
                                } catch (IOException e) {
                                    failure.compareAndSet(null, e);
                                }
                            });
            var upload =
                    new FutureTask<Void>(() ->
                            docker.copyArchiveToContainerCmd(containerId)
                                    .withTarInputStream(in)
                                    .withRemotePath("/")
                                    .exec());
            Thread uploader = Thread.ofVirtual().name("upload-to-container").start(upload);
            boolean done = false;
            try {
                upload.get(timeout.toNanos(), TimeUnit.NANOSECONDS);
                done = true;
            } catch (TimeoutException e) {
                throw new IOException(
                        "Copying the backup into the container did not finish within " + timeout);
            } catch (ExecutionException e) {
                // a local read error makes the daemon complain about the archive; report the cause
                if (failure.get() instanceof SourceException source) {
                    throw failed(source);
                }
                if (e.getCause() instanceof RuntimeException r) {
                    throw r;
                }
                throw failed(e.getCause());
            } finally {
                if (!done) {
                    in.close(); // unblocks the writer
                    uploader.interrupt();
                }
                // bounded: a read from a hung network share cannot be interrupted
                writer.join(Duration.ofSeconds(5));
            }
        }
        // a cut off archive can be accepted by the daemon, so the writer has the last word
        if (failure.get() != null) {
            throw failed(failure.get());
        }
    }

    private static IOException failed(Throwable cause) {
        return new IOException(
                "Could not copy the backup into the container: "
                        + (cause.getMessage() == null ? cause : cause.getMessage()),
                cause);
    }

    static void writeTar(Map<String, Path> files, Predicate<String> inDirectory, OutputStream out)
            throws IOException {
        try (var tar = new TarArchiveOutputStream(out, "UTF-8")) {
            tar.setBigNumberMode(TarArchiveOutputStream.BIGNUMBER_POSIX);
            tar.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX);
            for (var entry : new LinkedHashMap<>(files).entrySet()) {
                String target = entry.getKey().substring(1);
                Path source = entry.getValue();
                if (Files.isDirectory(source)) {
                    addDirectory(tar, target + "/");
                    addChildren(tar, target, source, inDirectory);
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

    private static void addChildren(
            TarArchiveOutputStream tar,
            String target,
            Path directory,
            Predicate<String> inDirectory)
            throws IOException {
        try (DirectoryStream<Path> children = Files.newDirectoryStream(directory)) {
            for (Path child : children) {
                String name = child.getFileName().toString();
                if (inDirectory.test(name) && Files.isRegularFile(child)) {
                    try {
                        addFile(tar, target + "/" + name, child);
                    } catch (SourceException e) {
                        // removed while copying, for example by WAL archive retention
                        if (!(e.getCause() instanceof NoSuchFileException)) {
                            throw e;
                        }
                    }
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
        InputStream in;
        long size;
        try {
            size = Files.size(file);
            in = Files.newInputStream(file);
        } catch (IOException e) {
            throw unreadable(file, e);
        }
        try (in) {
            var entry = new TarArchiveEntry(name);
            entry.setMode(0100644);
            entry.setSize(size);
            tar.putArchiveEntry(entry);
            byte[] buffer = new byte[BUFFER];
            long left = size;
            while (left > 0) {
                int read;
                try {
                    read = in.read(buffer, 0, (int) Math.min(buffer.length, left));
                } catch (IOException e) {
                    throw unreadable(file, e);
                }
                if (read < 0) {
                    throw new SourceException(
                            file.getFileName() + " became shorter while copying", null);
                }
                tar.write(buffer, 0, read);
                left -= read;
            }
            tar.closeArchiveEntry();
        }
    }

    private static SourceException unreadable(Path file, IOException cause) {
        return new SourceException(
                "could not read "
                        + file.getFileName()
                        + " ("
                        + cause.getClass().getSimpleName()
                        + ")",
                cause);
    }
}
