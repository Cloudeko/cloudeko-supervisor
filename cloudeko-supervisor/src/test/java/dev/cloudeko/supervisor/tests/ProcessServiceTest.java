package dev.cloudeko.supervisor.tests;

import static org.assertj.core.api.Assertions.assertThat;

import com.google.protobuf.Duration;
import com.google.protobuf.Timestamp;
import dev.cloudeko.supervisor.api.v1.CommandLine;
import dev.cloudeko.supervisor.api.v1.GetStatusRequest;
import dev.cloudeko.supervisor.api.v1.GetStatusResponse;
import dev.cloudeko.supervisor.api.v1.ListProcessesRequest;
import dev.cloudeko.supervisor.api.v1.LogStream;
import dev.cloudeko.supervisor.api.v1.Process;
import dev.cloudeko.supervisor.api.v1.ProcessServiceGrpcClient;
import dev.cloudeko.supervisor.api.v1.ProcessState;
import dev.cloudeko.supervisor.api.v1.RemoveProcessRequest;
import dev.cloudeko.supervisor.api.v1.RestartPolicy;
import dev.cloudeko.supervisor.api.v1.StartProcessRequest;
import dev.cloudeko.supervisor.api.v1.StopProcessRequest;
import dev.cloudeko.supervisor.api.v1.TailLogsRequest;
import dev.cloudeko.supervisor.api.v1.WaitProcessRequest;
import io.vertx.core.Future;
import io.vertx.grpc.common.GrpcStatus;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.stream.Stream;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ProcessServiceTest extends SupervisorTest {

  private static final int SIGTERM_EXIT_CODE = 143;

  @Nested
  class Start {

    @Test
    void runsAProgramAndReportsItsExit() throws TimeoutException {
      start();
      Instant started = Instant.now();

      Process running = startProcess("web-1/main", "exit", "3");
      Process exited = awaitEnd("web-1/main");

      assertThat(running.getState()).isEqualTo(ProcessState.PROCESS_STATE_RUNNING);
      assertThat(running.getPid()).isPositive();
      assertThat(exited.getState()).isEqualTo(ProcessState.PROCESS_STATE_EXITED);
      assertThat(exited.getExitCode()).isEqualTo(3);
      assertThat(exited.getPid()).isEqualTo(running.getPid());
      assertThat(Instant.ofEpochSecond(exited.getEndedAt().getSeconds())).isAfterOrEqualTo(started.minusSeconds(1));
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    void startsAProgramThatExitsAtOnce() throws TimeoutException {
      start();

      for (int i = 0; i < 20; i++) {
        callForMessage(ProcessServiceGrpcClient.StartProcess,
            StartProcessRequest.newBuilder().setRestartPolicy(RestartPolicy.RESTART_POLICY_NEVER).setId("quick-" + i)
                .setCommandLine(CommandLine.newBuilder().setProgram("/bin/sh").addAllArguments(List.of("-c", "exit 4"))
                    .setWorkingFolder(folder.toString()))
                .build());

        assertThat(awaitEnd("quick-" + i).getExitCode()).isEqualTo(4);
      }
    }

    @Test
    void startsAProcessThatExitedAgain() throws TimeoutException {
      start();
      startProcess("web-1/main", "exit", "3");
      awaitEnd("web-1/main");

      Process again = startProcess("web-1/main", "exit", "4");

      assertThat(again.getState()).isEqualTo(ProcessState.PROCESS_STATE_RUNNING);
      assertThat(awaitEnd("web-1/main").getExitCode()).isEqualTo(4);
    }

    @Test
    void refusesAProcessThatRuns() throws TimeoutException {
      start();
      startProcess("web-1/main", "sleep");

      Answer<Process> answer = call(ProcessServiceGrpcClient.StartProcess,
          StartProcessRequest.newBuilder().setRestartPolicy(RestartPolicy.RESTART_POLICY_NEVER)
              .setId("web-1/main").setCommandLine(commandLine("sleep")).build());

      assertStatus(answer, GrpcStatus.ALREADY_EXISTS, "Process 'web-1/main' runs.");
    }

    @ParameterizedTest
    @ValueSource(strings = { "", "/main", "web-1/", "web-1//main", ".web-1", "web 1/main", "web-1/../main",
        "web-1/m\u00e4in" })
    void refusesAnIdThatIsNotAProcessId(String id) throws TimeoutException {
      start();

      Answer<Process> answer = call(ProcessServiceGrpcClient.StartProcess,
          StartProcessRequest.newBuilder().setRestartPolicy(RestartPolicy.RESTART_POLICY_NEVER)
              .setId(id).setCommandLine(commandLine("exit", "0")).build());

      assertStatus(answer, GrpcStatus.INVALID_ARGUMENT, "'" + id + "' is not a process ID: names of 1 to 63 "
          + "letters, digits, '.', '_' and '-', each starting with a letter or a digit, joined by '/', at most 253 in "
          + "all.");
    }

    @Test
    void acceptsAnIdOfLettersDigitsDotsUnderscoresAndDashes() throws TimeoutException {
      start();

      assertThat(startProcess("Web-1.blue/main_2", "exit", "0").getId()).isEqualTo("Web-1.blue/main_2");
    }

    @Test
    void acceptsANameOf63AndAnIdOf253Characters() throws TimeoutException {
      start();
      String id = "a".repeat(63) + "/" + "b".repeat(63) + "/" + "c".repeat(63) + "/" + "d".repeat(61);

      assertThat(startProcess(id, "exit", "0").getId()).hasSize(253);
    }

    @Test
    void refusesANameOf64Characters() throws TimeoutException {
      start();

      Answer<Process> answer = call(ProcessServiceGrpcClient.StartProcess,
          StartProcessRequest.newBuilder().setRestartPolicy(RestartPolicy.RESTART_POLICY_NEVER)
              .setId("web-1/" + "m".repeat(64)).setCommandLine(commandLine("exit", "0")).build());

      assertThat(answer.status()).isEqualTo(GrpcStatus.INVALID_ARGUMENT);
    }

    @Test
    void refusesAnIdOf254Characters() throws TimeoutException {
      start();
      String id = "a".repeat(63) + "/" + "b".repeat(63) + "/" + "c".repeat(63) + "/" + "d".repeat(62);

      Answer<Process> answer = call(ProcessServiceGrpcClient.StartProcess,
          StartProcessRequest.newBuilder().setRestartPolicy(RestartPolicy.RESTART_POLICY_NEVER)
              .setId(id).setCommandLine(commandLine("exit", "0")).build());

      assertThat(answer.status()).isEqualTo(GrpcStatus.INVALID_ARGUMENT);
    }

    @Test
    void refusesAWorkingFolderThatIsNotAnAbsolutePath() throws TimeoutException {
      start();

      Answer<Process> answer = call(ProcessServiceGrpcClient.StartProcess,
          StartProcessRequest.newBuilder().setRestartPolicy(RestartPolicy.RESTART_POLICY_NEVER)
              .setId("web-1/main").setCommandLine(commandLine("exit", "0").toBuilder().setWorkingFolder("work")).build());

      assertStatus(answer, GrpcStatus.INVALID_ARGUMENT, "Working folder 'work' is not an absolute path.");
    }

    @Test
    void refusesARequestWithoutACommandLine() throws TimeoutException {
      start();

      Answer<Process> answer = call(ProcessServiceGrpcClient.StartProcess,
          StartProcessRequest.newBuilder().setRestartPolicy(RestartPolicy.RESTART_POLICY_NEVER)
              .setId("web-1/main").build());

      assertStatus(answer, GrpcStatus.INVALID_ARGUMENT, "Program '' is not an absolute path.");
    }

    @Test
    void runsWithItsEnvironmentOverTheSupervisors() throws TimeoutException {
      start();
      CommandLine describe = commandLine("describe", "WEATHER_UNITS", "PATH").toBuilder().putEnvironment(
          "WEATHER_UNITS", "metric").build();
      callForMessage(ProcessServiceGrpcClient.StartProcess,
          StartProcessRequest.newBuilder().setRestartPolicy(RestartPolicy.RESTART_POLICY_NEVER).setId("web-1/main")
              .setCommandLine(describe).build());
      awaitEnd("web-1/main");

      List<String> lines = readStdout("web-1/main").stream().map(String::strip).toList();

      assertThat(lines.get(0)).isEqualTo("metric");
      assertThat(lines.get(1)).isEqualTo(System.getenv("PATH"));
    }

    @Test
    void sendsTheStreamsItLogsToTheSupervisorsLog() throws TimeoutException {
      List<LogRecord> records = new CopyOnWriteArrayList<>();
      Handler handler = new Handler() {

        @Override
        public void publish(LogRecord record) {
          if (record.getLoggerName().startsWith("process.web-1/main.")) {
            records.add(record);
          }
        }

        @Override
        public void flush() {
        }

        @Override
        public void close() {
        }
      };
      Logger.getLogger("").addHandler(handler);
      try {
        start();
        callForMessage(ProcessServiceGrpcClient.StartProcess,
            StartProcessRequest.newBuilder().setRestartPolicy(RestartPolicy.RESTART_POLICY_NEVER).setId("web-1/main")
                .setCommandLine(commandLine("print", "out\nlast", "err")).addLoggedStreams(LogStream.LOG_STREAM_STDOUT)
                .build());
        awaitEnd("web-1/main");
      } finally {
        Logger.getLogger("").removeHandler(handler);
      }

      assertThat(records).extracting(LogRecord::getLoggerName).containsOnly("process.web-1/main.stdout");
      assertThat(records).extracting(LogRecord::getMessage).containsExactly("out", "last");
    }

    @Test
    void refusesAnUnspecifiedLoggedStreamAndKeepsNothing() throws TimeoutException, IOException {
      start();

      Answer<Process> answer = call(ProcessServiceGrpcClient.StartProcess,
          StartProcessRequest.newBuilder().setRestartPolicy(RestartPolicy.RESTART_POLICY_NEVER)
              .setId("web-1/main").setCommandLine(commandLine("exit", "0")).addLoggedStreams(LogStream.LOG_STREAM_STDOUT)
              .addLoggedStreams(LogStream.LOG_STREAM_UNSPECIFIED).build());

      assertStatus(answer, GrpcStatus.INVALID_ARGUMENT, "The request names an unspecified stream.");
      assertThat(callForMessage(ProcessServiceGrpcClient.ListProcesses, ListProcessesRequest.getDefaultInstance())
          .getProcessesList()).isEmpty();
      try (Stream<Path> folders = Files.list(dataDirectory.resolve("processes"))) {
        assertThat(folders).isEmpty();
      }
    }

    @Test
    void refusesAProgramThatIsNotAnAbsolutePath() throws TimeoutException {
      start();

      Answer<Process> answer = call(ProcessServiceGrpcClient.StartProcess,
          StartProcessRequest.newBuilder().setRestartPolicy(RestartPolicy.RESTART_POLICY_NEVER)
              .setId("web-1/main").setCommandLine(commandLine("exit", "0").toBuilder().setProgram("java")).build());

      assertStatus(answer, GrpcStatus.INVALID_ARGUMENT, "Program 'java' is not an absolute path.");
      assertThat(callForMessage(ProcessServiceGrpcClient.ListProcesses, ListProcessesRequest.getDefaultInstance())
          .getProcessesList()).isEmpty();
    }

    @Test
    void failsAProgramThatCannotStartAndKeepsNothing() throws TimeoutException, IOException {
      start();
      CommandLine missing = commandLine().toBuilder().setProgram(folder.resolve("missing").toString()).build();

      Answer<Process> answer = call(ProcessServiceGrpcClient.StartProcess,
          StartProcessRequest.newBuilder().setRestartPolicy(RestartPolicy.RESTART_POLICY_NEVER)
              .setId("web-1/main").setCommandLine(missing).build());

      assertThat(answer.status()).isEqualTo(GrpcStatus.FAILED_PRECONDITION);
      assertThat(answer.message()).startsWith("Process 'web-1/main' cannot start: ");
      assertThat(callForMessage(ProcessServiceGrpcClient.ListProcesses, ListProcessesRequest.getDefaultInstance())
          .getProcessesList()).isEmpty();
      try (var folders = Files.list(dataDirectory.resolve("processes"))) {
        assertThat(folders).isEmpty();
      }
    }
  }

  @Nested
  class Stop {

    @Test
    @DisabledOnOs(OS.WINDOWS)
    void stopsEveryProcessOfTheTree() throws TimeoutException, IOException, InterruptedException {
      start();
      Path childPidFile = folder.resolve("child.pid");
      startProcess("web-1/main", "start-child", childPidFile.toString());
      long childPid = Long.parseLong(awaitFile(childPidFile));

      Process stopped = callForMessage(ProcessServiceGrpcClient.StopProcess, StopProcessRequest.newBuilder()
          .setId("web-1/main").setTimeout(Duration.newBuilder().setSeconds(5)).build());

      assertThat(stopped.getState()).isEqualTo(ProcessState.PROCESS_STATE_EXITED);
      assertThat(stopped.getExitCode()).isEqualTo(SIGTERM_EXIT_CODE);
      assertThat(ProcessHandle.of(childPid).filter(ProcessHandle::isAlive)).isEmpty();
    }

    @Test
    void returnsAProcessThatExitedAsItIs() throws TimeoutException {
      start();
      startProcess("web-1/main", "exit", "3");
      Process exited = awaitEnd("web-1/main");

      Process stopped = callForMessage(ProcessServiceGrpcClient.StopProcess, StopProcessRequest.newBuilder()
          .setId("web-1/main").setTimeout(Duration.newBuilder().setSeconds(5)).build());

      assertThat(stopped).isEqualTo(exited);
    }

    @Test
    void refusesARequestWithoutATimeout() throws TimeoutException {
      start();
      startProcess("web-1/main", "sleep");

      Answer<Process> answer = call(ProcessServiceGrpcClient.StopProcess, StopProcessRequest.newBuilder()
          .setId("web-1/main").build());

      assertStatus(answer, GrpcStatus.INVALID_ARGUMENT, "The request has no timeout.");
    }

    @Test
    void refusesANegativeTimeout() throws TimeoutException {
      start();
      startProcess("web-1/main", "sleep");

      Answer<Process> answer = call(ProcessServiceGrpcClient.StopProcess, StopProcessRequest.newBuilder()
          .setId("web-1/main").setTimeout(Duration.newBuilder().setSeconds(-1)).build());

      assertStatus(answer, GrpcStatus.INVALID_ARGUMENT, "The request has timeout PT-1S.");
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    void stopsEveryProcessWhenTheSupervisorStops() throws TimeoutException {
      start();
      Process running = startProcess("web-1/main", "sleep");

      restart();

      assertThat(ProcessHandle.of(running.getPid()).filter(ProcessHandle::isAlive)).isEmpty();
      Process exited = awaitEnd("web-1/main");
      assertThat(exited.getState()).isEqualTo(ProcessState.PROCESS_STATE_EXITED);
      assertThat(exited.getExitCode()).isEqualTo(SIGTERM_EXIT_CODE);
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    void refusesAStartOnceTheSupervisorStops() throws TimeoutException, IOException, InterruptedException {
      start();
      Process stubborn = startProcess("web-1/main", "ignore-term");
      awaitStdout("web-1/main", "started");
      Future<Void> stopped = beginStop();
      awaitStdout("web-1/main", "term");

      Answer<Process> answer = call(ProcessServiceGrpcClient.StartProcess,
          StartProcessRequest.newBuilder().setRestartPolicy(RestartPolicy.RESTART_POLICY_NEVER).setId(
              "web-2/main").setCommandLine(commandLine("sleep")).build());

      assertStatus(answer, GrpcStatus.UNAVAILABLE, "The supervisor stops.");
      stopped.await(TIMEOUT);
      assertThat(ProcessHandle.of(stubborn.getPid()).filter(ProcessHandle::isAlive)).isEmpty();
      try (Stream<Path> folders = Files.list(dataDirectory.resolve("processes"))) {
        assertThat(folders).hasSize(1);
      }
    }
  }

  @Nested
  class Keep {

    @Test
    void listsEveryProcessSortedById() throws TimeoutException {
      start();
      startProcess("web-2/main", "exit", "0");
      startProcess("web-1/main", "sleep");

      List<Process> processes = callForMessage(ProcessServiceGrpcClient.ListProcesses, ListProcessesRequest
          .getDefaultInstance()).getProcessesList();

      assertThat(processes).extracting(Process::getId).containsExactly("web-1/main", "web-2/main");
    }

    @Test
    void countsTheProcessesThatRunAndThatExited() throws TimeoutException {
      start();
      startProcess("web-1/main", "exit", "0");
      awaitEnd("web-1/main");
      startProcess("web-2/main", "sleep");

      GetStatusResponse status = callForMessage(ProcessServiceGrpcClient.GetStatus, GetStatusRequest
          .getDefaultInstance());

      assertThat(status.getRunningProcesses()).isEqualTo(1);
      assertThat(status.getExitedProcesses()).isEqualTo(1);
      assertThat(status.getVersion()).isNotEmpty();
    }

    @Test
    void keepsAProcessThatExitedAcrossARestart() throws TimeoutException {
      start();
      startProcess("web-1/main", "exit", "3");
      Process exited = awaitEnd("web-1/main");

      restart();

      assertThat(callForMessage(ProcessServiceGrpcClient.ListProcesses, ListProcessesRequest.getDefaultInstance())
          .getProcessesList()).containsExactly(exited);
    }

    @Test
    void removesAProcessThatExitedAndItsOutput() throws TimeoutException, IOException {
      start();
      startProcess("web-1/main", "exit", "0");
      awaitEnd("web-1/main");

      callForMessage(ProcessServiceGrpcClient.RemoveProcess, RemoveProcessRequest.newBuilder().setId("web-1/main")
          .build());

      assertStatus(call(ProcessServiceGrpcClient.WaitProcess, WaitProcessRequest.newBuilder().setId("web-1/main")
          .build()), GrpcStatus.NOT_FOUND, "Process 'web-1/main' does not exist.");
      try (var folders = Files.list(dataDirectory.resolve("processes"))) {
        assertThat(folders).isEmpty();
      }
    }

    @Test
    void refusesToRemoveAProcessThatRuns() throws TimeoutException {
      start();
      startProcess("web-1/main", "sleep");

      Answer<?> answer = call(ProcessServiceGrpcClient.RemoveProcess, RemoveProcessRequest.newBuilder().setId(
          "web-1/main").build());

      assertStatus(answer, GrpcStatus.FAILED_PRECONDITION, "Process 'web-1/main' runs.");
    }

    @Test
    void refusesToRemoveAnIdThatNamesNoProcess() throws TimeoutException {
      start();

      Answer<?> answer = call(ProcessServiceGrpcClient.RemoveProcess, RemoveProcessRequest.newBuilder().setId(
          "web-1/main").build());

      assertStatus(answer, GrpcStatus.NOT_FOUND, "Process 'web-1/main' does not exist.");
    }

    @Test
    void startsTheOutputOfAProcessRemovedAndStartedAgainFromNothing() throws TimeoutException {
      start();
      startProcess("web-1/main", "count", "2");
      awaitEnd("web-1/main");
      callForMessage(ProcessServiceGrpcClient.RemoveProcess, RemoveProcessRequest.newBuilder().setId("web-1/main")
          .build());

      startProcess("web-1/main", "count", "1");
      awaitEnd("web-1/main");

      assertThat(readStdout("web-1/main")).map(String::strip).containsExactly("line 1");
    }

    @Test
    void refusesAnIdThatNamesNoProcess() throws TimeoutException {
      start();

      Answer<Process> answer = call(ProcessServiceGrpcClient.StopProcess, StopProcessRequest.newBuilder()
          .setId("web-1/main").setTimeout(Duration.newBuilder().setSeconds(5)).build());

      assertStatus(answer, GrpcStatus.NOT_FOUND, "Process 'web-1/main' does not exist.");
    }
  }

  @Nested
  class Crash {

    @Test
    void killsAProcessThatRanWhenTheSupervisorStoppedAndKeepsItLost() throws Exception {
      java.lang.Process left = new ProcessBuilder(new TestCommand("sleep").commandLine()).start();
      Instant startTime = left.info().startInstant().orElseThrow();
      writeProcess(Process.newBuilder().setId("web-1/main").setState(ProcessState.PROCESS_STATE_RUNNING).setPid(left
          .pid()).setStartedAt(Timestamp.newBuilder().setSeconds(startTime.getEpochSecond()).setNanos(
              startTime
                  .getNano()))
          .build());

      start();

      assertThat(left.onExit().get(TIMEOUT.toSeconds(), TimeUnit.SECONDS).isAlive()).isFalse();
      Process lost = awaitEnd("web-1/main");
      assertThat(lost.getState()).isEqualTo(ProcessState.PROCESS_STATE_LOST);
      assertThat(lost.hasExitCode()).isFalse();
      assertThat(lost.hasEndedAt()).isTrue();
    }

    @Test
    void countsALostProcessAsNoLongerRunning() throws TimeoutException, IOException {
      writeProcess(Process.newBuilder().setId("web-1/main").setState(ProcessState.PROCESS_STATE_RUNNING).setPid(
          Long.MAX_VALUE).setStartedAt(Timestamp.newBuilder().setSeconds(1)).build());

      start();

      GetStatusResponse status = callForMessage(ProcessServiceGrpcClient.GetStatus, GetStatusRequest
          .getDefaultInstance());
      assertThat(status.getRunningProcesses()).isZero();
      assertThat(status.getExitedProcesses()).isEqualTo(1);
      assertThat(awaitEnd("web-1/main").getState()).isEqualTo(ProcessState.PROCESS_STATE_LOST);
    }

    @Test
    void deletesAFolderWithoutARecord() throws TimeoutException, IOException {
      Path left = dataDirectory.resolve("processes").resolve("left");
      Files.createDirectories(left);
      Files.writeString(left.resolve("journal.1"), "started");

      start();

      assertThat(left).doesNotExist();
    }
  }

  private List<String> readStdout(String id) throws TimeoutException {
    return call(ProcessServiceGrpcClient.TailLogs, TailLogsRequest.newBuilder().setId(id).addStreams(
        LogStream.LOG_STREAM_STDOUT).setAfterSequence(0).build()).messages().stream().map(message -> message
            .getEntry().getData().toStringUtf8())
        .toList();
  }

  private void awaitStdout(String id, String line) throws TimeoutException, InterruptedException {
    Instant deadline = Instant.now().plus(TIMEOUT);
    while (!readStdout(id).contains(line)) {
      assertThat(Instant.now()).as("line '" + line + "' of '" + id + "' by " + deadline).isBefore(deadline);
      Thread.sleep(10);
    }
  }

  private String awaitFile(Path file) throws IOException, InterruptedException {
    Instant deadline = Instant.now().plus(TIMEOUT);
    while (!Files.exists(file) || Files.size(file) == 0) {
      assertThat(Instant.now()).as("file '" + file + "' by " + deadline).isBefore(deadline);
      Thread.sleep(10);
    }
    return Files.readString(file);
  }
}
