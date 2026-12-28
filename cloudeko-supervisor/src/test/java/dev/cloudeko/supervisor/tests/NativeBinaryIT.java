package dev.cloudeko.supervisor.tests;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardWatchEventKinds;
import java.nio.file.WatchKey;
import java.nio.file.WatchService;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.io.TempDirDeletionStrategy;

class NativeBinaryIT {

  private static final Duration TIMEOUT = Duration.ofSeconds(30);

  private final Path binary = Path.of(System.getProperty("cloudeko.supervisor.binary"));

  @TempDir(deletionStrategy = TempDirDeletionStrategy.IgnoreFailures.class)
  private Path folder;

  private Process process;

  @AfterEach
  void stopBinary() throws InterruptedException, ExecutionException, TimeoutException {
    if (process != null) {
      process.descendants().forEach(ProcessHandle::destroyForcibly);
      process.destroyForcibly();
      process.onExit().get(TIMEOUT.toSeconds(), TimeUnit.SECONDS);
    }
  }

  @Test
  void exitsWithTwoWithoutArguments() throws IOException, InterruptedException, ExecutionException,
      TimeoutException {
    process = new ProcessBuilder(binary.toString()).inheritIO().start();

    int exitCode = process.onExit().get(TIMEOUT.toSeconds(), TimeUnit.SECONDS).exitValue();

    assertThat(exitCode).isEqualTo(2);
  }

  @Test
  void opensItsSocketAndStartsItsService() throws IOException, InterruptedException {
    Path socket = start();

    assertThat(socket).exists();
    assertThat(probe()).isNotEmptyFile();
  }

  @Test
  @EnabledOnOs({ OS.LINUX, OS.MAC })
  void exitsWithZeroOnSigterm() throws IOException, InterruptedException, ExecutionException, TimeoutException {
    start();

    process.destroy();
    int exitCode = process.onExit().get(TIMEOUT.toSeconds(), TimeUnit.SECONDS).exitValue();

    assertThat(exitCode).isZero();
  }

  private Path start() throws IOException, InterruptedException {
    Path servicesFile = Files.writeString(folder.resolve("services.yaml"), servicesYaml());
    Path socketFolder = Files.createDirectory(folder.resolve("socket"));
    Path socket = socketFolder.resolve("supervisor.sock");
    try (WatchService socketWatcher = socketFolder.getFileSystem().newWatchService();
        WatchService probeWatcher = folder.getFileSystem().newWatchService()) {
      socketFolder.register(socketWatcher, StandardWatchEventKinds.ENTRY_CREATE);
      folder.register(probeWatcher, StandardWatchEventKinds.ENTRY_CREATE, StandardWatchEventKinds.ENTRY_MODIFY);
      process = new ProcessBuilder(binary.toString(), servicesFile.toString(), folder.resolve("data").toString(),
          socket.toString())
          .inheritIO()
          .start();
      assertThat(socketWatcher.poll(TIMEOUT.toSeconds(), TimeUnit.SECONDS)).as("the socket after %s", TIMEOUT)
          .isNotNull();
      awaitProbe(probeWatcher);
    }
    return socket;
  }

  private void awaitProbe(WatchService watcher) throws IOException, InterruptedException {
    Instant deadline = Instant.now().plus(TIMEOUT);
    while (!Files.exists(probe()) || Files.size(probe()) == 0) {
      WatchKey key = watcher.poll(Duration.between(Instant.now(), deadline).toMillis(), TimeUnit.MILLISECONDS);
      assertThat(key).as("the probe after %s", TIMEOUT).isNotNull();
      key.pollEvents();
      key.reset();
    }
  }

  private String servicesYaml() {
    if (OS.current() == OS.WINDOWS) {
      return """
          probe:
            program: 'C:\\Windows\\System32\\cmd.exe'
            arguments: ['/c', 'echo started> %s']
          """.formatted(probe());
    }
    return """
        probe:
          program: /bin/sh
          arguments: [-c, 'echo started > %s; exec sleep 1000']
        """.formatted(probe());
  }

  private Path probe() {
    return folder.resolve("probe");
  }
}
