package pl.coderion.pgrestorecheck.restore;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.function.Predicate;

import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.api.command.CopyArchiveToContainerCmd;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.RETURNS_SELF;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ContainerFilesTest {

    private static final Predicate<String> ALL = name -> true;
    private static final Duration LONG = Duration.ofSeconds(30);

    @TempDir Path tmp;

    /** name to content ("" for directories), in archive order */
    private static Map<String, String> read(byte[] archive) throws IOException {
        Map<String, String> entries = new LinkedHashMap<>();
        try (var tar = new TarArchiveInputStream(new ByteArrayInputStream(archive))) {
            TarArchiveEntry e;
            while ((e = tar.getNextEntry()) != null) {
                assertThat(e.getMode() & 0777).isEqualTo(e.isDirectory() ? 0755 : 0644);
                entries.put(e.getName(), new String(tar.readAllBytes(), StandardCharsets.UTF_8));
            }
        }
        return entries;
    }

    private interface Daemon {
        void receive(InputStream tar) throws Exception;
    }

    /** A Docker client whose upload is played by {@code daemon}. */
    private static DockerClient docker(Daemon daemon) {
        DockerClient client = mock(DockerClient.class);
        var cmd = mock(CopyArchiveToContainerCmd.class, RETURNS_SELF);
        when(client.copyArchiveToContainerCmd("id")).thenReturn(cmd);
        var stream = ArgumentCaptor.forClass(InputStream.class);
        doAnswer(
                        call -> {
                            verify(cmd).withTarInputStream(stream.capture());
                            daemon.receive(stream.getValue());
                            return null;
                        })
                .when(cmd)
                .exec();
        return client;
    }

    private Path backup() throws IOException {
        return Files.writeString(tmp.resolve("shop.dump"), "x".repeat(500_000));
    }

    @Test
    void writesAFileAndTheFilesOfADirectoryAtTheirContainerPaths() throws Exception {
        Path backup = Files.writeString(tmp.resolve("shop.dump"), "dump");
        Path wal = Files.createDirectories(tmp.resolve("wal"));
        Files.writeString(wal.resolve("000000010000000000000001"), "segment");
        Files.createDirectories(wal.resolve("subdirectory"));
        Map<String, Path> files = new LinkedHashMap<>();
        files.put("/backup/dump", backup);
        files.put("/wal", wal);
        var out = new ByteArrayOutputStream();

        ContainerFiles.writeTar(files, ALL, out);

        assertThat(read(out.toByteArray()))
                .containsExactly(
                        Map.entry("backup/", ""),
                        Map.entry("backup/dump", "dump"),
                        Map.entry("wal/", ""),
                        Map.entry("wal/000000010000000000000001", "segment"));
    }

    @Test
    void copiesOnlyTheSelectedFilesOfADirectory() throws Exception {
        Path wal = Files.createDirectories(tmp.resolve("wal"));
        Files.writeString(wal.resolve("old"), "1");
        Files.writeString(wal.resolve("new"), "2");
        var out = new ByteArrayOutputStream();

        ContainerFiles.writeTar(Map.of("/wal", wal), "new"::equals, out);

        assertThat(read(out.toByteArray())).containsOnlyKeys("wal/", "wal/new");
    }

    @Test
    void sendsTheWholeArchiveToTheDaemon() throws Exception {
        Path backup = backup();
        var received = new ByteArrayOutputStream();

        ContainerFiles.copy(
                docker(tar -> tar.transferTo(received)),
                "id",
                Map.of("/backup/dump", backup),
                ALL,
                LONG);

        assertThat(read(received.toByteArray()).get("backup/dump"))
                .isEqualTo(Files.readString(backup));
    }

    @Test
    void anUncheckedErrorWhileReadingFailsTheCopyEvenIfTheDaemonAcceptsIt() throws Exception {
        Path wal = Files.createDirectories(tmp.resolve("wal"));
        Files.writeString(wal.resolve("segment"), "1");
        Predicate<String> broken =
                name -> {
                    throw new UncheckedIOException(new IOException("share went away"));
                };

        assertThatThrownBy(() ->
                        ContainerFiles.copy(
                                docker(InputStream::readAllBytes),
                                "id",
                                Map.of("/wal", wal),
                                broken,
                                LONG))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("share went away");
    }

    @Test
    void aLocalReadErrorIsReportedInsteadOfTheDaemonsComplaint() {
        Daemon complains =
                tar -> {
                    tar.readAllBytes();
                    throw new IllegalStateException("unexpected EOF");
                };

        assertThatThrownBy(() ->
                        ContainerFiles.copy(
                                docker(complains),
                                "id",
                                Map.of("/backup/dump", tmp.resolve("missing.dump")),
                                ALL,
                                LONG))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("could not read missing.dump");
    }

    @Test
    void anErrorOfTheDaemonIsReportedWhenTheFilesAreFine() throws Exception {
        Path backup = backup();
        Daemon full =
                tar -> {
                    throw new IllegalStateException("no space left on device");
                };

        assertThatThrownBy(() ->
                        ContainerFiles.copy(
                                docker(full), "id", Map.of("/backup/dump", backup), ALL, LONG))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("no space left on device");
    }

    @Test
    void aDaemonThatStopsReadingRunsIntoTheTimeout() throws Exception {
        Path backup = backup();
        var never = new CountDownLatch(1);

        assertThatThrownBy(() ->
                        ContainerFiles.copy(
                                docker(tar -> never.await()),
                                "id",
                                Map.of("/backup/dump", backup),
                                ALL,
                                Duration.ofMillis(500)))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("did not finish within");
    }

    @Test
    void startupTimeDoesNotIncludeTheCopy() {
        long second = 1_000_000_000L;

        assertThat(DockerDatabaseRestorer.startupMillis(0, 10 * second, 7 * second))
                .isEqualTo(3000);
        assertThat(DockerDatabaseRestorer.startupMillis(0, 10 * second, 0)).isEqualTo(10_000);
    }
}
