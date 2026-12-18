package dev.cloudeko.supervisor.tests;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import com.google.protobuf.Duration;
import dev.cloudeko.supervisor.api.v1.ListProcessesRequest;
import dev.cloudeko.supervisor.api.v1.LogEntry;
import dev.cloudeko.supervisor.api.v1.LogStream;
import dev.cloudeko.supervisor.api.v1.Process;
import dev.cloudeko.supervisor.api.v1.ProcessServiceGrpcClient;
import dev.cloudeko.supervisor.api.v1.ProcessState;
import dev.cloudeko.supervisor.api.v1.RemoveProcessRequest;
import dev.cloudeko.supervisor.api.v1.StartProcessRequest;
import dev.cloudeko.supervisor.api.v1.StopProcessRequest;
import dev.cloudeko.supervisor.api.v1.TailLogsRequest;
import dev.cloudeko.supervisor.api.v1.TailLogsResponse;
import dev.cloudeko.supervisor.api.v1.WaitProcessRequest;
import io.vertx.grpc.common.GrpcStatus;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;

class ServicesTest extends SupervisorTest {

  private static final Path JAVA = new TestCommand().program();

  @Nested
  class Run {

    @Test
    void runsEachServiceOnceTheSupervisorStarts() throws IOException, TimeoutException {
      Files.writeString(servicesFile, service("web", JAVA, "sleep") + service("database", JAVA, "sleep"));

      start();

      assertThat(listProcesses()).extracting(Process::getId, Process::getState).containsExactly(
          tuple("database", ProcessState.PROCESS_STATE_RUNNING),
          tuple("web", ProcessState.PROCESS_STATE_RUNNING));
    }

    @Test
    void keepsTheOutputOfAServiceInItsJournal() throws IOException, TimeoutException, InterruptedException {
      Files.writeString(servicesFile, service("web", JAVA, "sleep"));

      start();

      assertThat(awaitEntries("web", 1)).extracting(entry -> entry.getData().toStringUtf8()).containsExactly(
          "started");
    }

    @Test
    void runsAServiceWithItsEnvironmentAsText() throws IOException, TimeoutException, InterruptedException {
      Files.writeString(servicesFile, service("web", JAVA, "describe", "PORT") + "  environment:\n    PORT: 8080\n");

      start();

      assertThat(awaitEntries("web", 2)).extracting(entry -> entry.getData().toStringUtf8()).startsWith("8080");
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    void runsAServiceInTheFolderOfItsFileAndFindsARelativeProgramFromThere() throws IOException, TimeoutException,
        InterruptedException {
      Path distribution = Files.createDirectories(folder.resolve("distribution"));
      Files.createSymbolicLink(Files.createDirectories(distribution.resolve("bin")).resolve("java"), JAVA);
      servicesFile = Files.writeString(distribution.resolve("services.yaml"), service("web", Path.of("bin/java"),
          "describe"));

      start();

      assertThat(awaitEntries("web", 1)).extracting(entry -> entry.getData().toStringUtf8()).containsExactly(
          distribution.toAbsolutePath().toString());
    }

    @Test
    void waitsForTheRunOfAServiceToEnd() throws IOException, TimeoutException {
      Files.writeString(servicesFile, service("web", JAVA, "exit", "3"));

      start();

      assertThat(callForMessage(ProcessServiceGrpcClient.WaitProcess, WaitProcessRequest.newBuilder().setId("web")
          .build()).getExitCode()).isEqualTo(3);
    }
  }

  @Nested
  class Restart {

    @Test
    void startsAServiceAgainAfterItExitsWithADelayThatDoubles() throws IOException, TimeoutException,
        InterruptedException {
      Files.writeString(servicesFile, service("web", JAVA, "count", "1"));

      start();

      List<Long> times = awaitEntries("web", 3).stream().map(entry -> entry.getTime().getSeconds() * 1000 + entry
          .getTime().getNanos() / 1_000_000).toList();
      assertThat(times.get(1) - times.get(0)).isBetween(1000L, 1999L);
      assertThat(times.get(2) - times.get(1)).isBetween(2000L, 3999L);
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    void triesAServiceWhoseProgramIsMissingAgain() throws IOException, TimeoutException, InterruptedException {
      Path program = folder.resolve("java");
      Files.writeString(servicesFile, service("web", program, "sleep"));
      start();
      assertThat(listProcesses()).isEmpty();

      Files.createSymbolicLink(program, JAVA);

      assertThat(awaitEntries("web", 1)).extracting(entry -> entry.getData().toStringUtf8()).containsExactly(
          "started");
    }

    @Test
    void goesOnWithTheJournalOfAServiceAcrossARestartOfTheSupervisor() throws IOException, TimeoutException,
        InterruptedException {
      Files.writeString(servicesFile, service("web", JAVA, "sleep"));
      start();
      awaitEntries("web", 1);

      restart();

      assertThat(awaitEntries("web", 2)).extracting(LogEntry::getSequence, entry -> entry.getData().toStringUtf8())
          .containsExactly(tuple(1L, "started"),
              tuple(2L, "started"));
    }

    @Test
    void startsNoServiceGoneFromTheFileAndLetsACallerRemoveIt() throws IOException, TimeoutException,
        InterruptedException {
      Files.writeString(servicesFile, service("web", JAVA, "sleep"));
      start();
      awaitEntries("web", 1);
      stop();
      Files.writeString(servicesFile, "{}\n");

      start();

      assertThat(listProcesses()).extracting(Process::getState).containsExactly(ProcessState.PROCESS_STATE_EXITED);
      assertThat(call(ProcessServiceGrpcClient.RemoveProcess, RemoveProcessRequest.newBuilder().setId("web").build())
          .status()).isEqualTo(GrpcStatus.OK);
      assertThat(listProcesses()).isEmpty();
    }
  }

  @Nested
  class Refuse {

    @Test
    void refusesToStartTheIdOfAServiceThatNeverRan() throws IOException, TimeoutException {
      Files.writeString(servicesFile, service("web", folder.resolve("missing"), "sleep"));
      start();

      Answer<Process> answer = call(ProcessServiceGrpcClient.StartProcess, StartProcessRequest.newBuilder().setId(
          "web").setCommandLine(commandLine("sleep")).build());

      assertStatus(answer, GrpcStatus.ALREADY_EXISTS, "Process 'web' is a service.");
      assertThat(listProcesses()).isEmpty();
    }

    @Test
    void refusesToStopAServiceAndKeepsItRunning() throws IOException, TimeoutException {
      Files.writeString(servicesFile, service("web", JAVA, "sleep"));
      start();

      Answer<Process> answer = call(ProcessServiceGrpcClient.StopProcess, StopProcessRequest.newBuilder().setId("web")
          .setTimeout(Duration.newBuilder().setSeconds(1)).build());

      assertStatus(answer, GrpcStatus.FAILED_PRECONDITION, "Process 'web' is a service, which the supervisor runs.");
      assertThat(listProcesses()).extracting(Process::getState).containsExactly(ProcessState.PROCESS_STATE_RUNNING);
    }

    @Test
    void refusesToRemoveAService() throws IOException, TimeoutException {
      Files.writeString(servicesFile, service("web", JAVA, "exit", "0"));
      start();

      Answer<?> answer = call(ProcessServiceGrpcClient.RemoveProcess, RemoveProcessRequest.newBuilder().setId("web")
          .build());

      assertStatus(answer, GrpcStatus.FAILED_PRECONDITION, "Process 'web' is a service, which the supervisor runs.");
      assertThat(listProcesses()).extracting(Process::getId).containsExactly("web");
    }
  }

  @Test
  @DisabledOnOs(OS.WINDOWS)
  void stopsTheProcessesOfCallersFirstThenTheServicesInTheReverseOfTheirOrder() throws IOException, TimeoutException,
      InterruptedException {
    Path stops = folder.resolve("stops");
    Files.writeString(servicesFile, service("web", JAVA, "record-stop", stops.toString(), "web")
        + service("database", JAVA, "record-stop", stops.toString(), "database")
        + service("cache", JAVA, "record-stop", stops.toString(), "cache"));
    start();
    startProcess("job", "record-stop", stops.toString(), "job");
    for (String id : List.of("web", "database", "cache", "job")) {
      awaitEntries(id, 1);
    }

    stop();

    assertThat(Files.readAllLines(stops)).containsExactly("job", "cache", "database", "web");
  }

  private List<Process> listProcesses() throws TimeoutException {
    return callForMessage(ProcessServiceGrpcClient.ListProcesses, ListProcessesRequest.getDefaultInstance())
        .getProcessesList();
  }

  private List<LogEntry> awaitEntries(String id, int count) throws TimeoutException, InterruptedException {
    Instant deadline = Instant.now().plus(TIMEOUT);
    while (true) {
      Answer<TailLogsResponse> answer = call(ProcessServiceGrpcClient.TailLogs, TailLogsRequest.newBuilder().setId(id)
          .addStreams(LogStream.LOG_STREAM_STDOUT).setAfterSequence(0).build());
      List<LogEntry> entries = answer.messages().stream().map(TailLogsResponse::getEntry).toList();
      if (entries.size() >= count) {
        return entries;
      }
      assertThat(Instant.now()).as(count + " entries of '" + id + "' by " + deadline).isBefore(deadline);
      Thread.sleep(50);
    }
  }
}
