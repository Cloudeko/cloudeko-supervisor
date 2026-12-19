package dev.cloudeko.supervisor.tests;

import static org.assertj.core.api.Assertions.assertThat;

import com.google.protobuf.Duration;
import dev.cloudeko.supervisor.api.v1.Process;
import dev.cloudeko.supervisor.api.v1.ProcessServiceGrpcClient;
import dev.cloudeko.supervisor.api.v1.ProcessState;
import dev.cloudeko.supervisor.api.v1.RemoveProcessRequest;
import dev.cloudeko.supervisor.api.v1.RestartPolicy;
import dev.cloudeko.supervisor.api.v1.StartProcessRequest;
import dev.cloudeko.supervisor.api.v1.StopProcessRequest;
import io.vertx.grpc.common.GrpcStatus;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeoutException;
import java.util.stream.Stream;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;

class RestartPolicyTest extends SupervisorTest {

  private static final long PAST_FIRST_DELAY_MILLIS = 2000;

  @Nested
  class Always {

    @Test
    void startsAProcessAgainEachTimeItExitsAndCountsTheRestarts() throws TimeoutException, InterruptedException {
      start();

      Process first = startProcess("web-1/main", RestartPolicy.RESTART_POLICY_ALWAYS, "count", "1");
      Process again = awaitProcess("web-1/main", process -> process.getRestarts() == 1);

      assertThat(first.getRestarts()).isZero();
      assertThat(again.getPid()).isNotEqualTo(first.getPid());
      assertThat(awaitEntries("web-1/main", 2)).extracting(entry -> entry.getData().toStringUtf8()).startsWith(
          "line 1", "line 1");
    }

    @Test
    void waitsADelayThatDoublesAfterEachQuickExit() throws TimeoutException, InterruptedException {
      start();

      startProcess("web-1/main", RestartPolicy.RESTART_POLICY_ALWAYS, "count", "1");

      List<Long> times = awaitEntries("web-1/main", 3).stream().map(entry -> entry.getTime().getSeconds() * 1000
          + entry.getTime().getNanos() / 1_000_000).toList();
      assertThat(times.get(1) - times.get(0)).isBetween(1000L, 1999L);
      assertThat(times.get(2) - times.get(1)).isBetween(2000L, 3999L);
      assertThat(awaitProcess("web-1/main", process -> process.getRestarts() >= 2).getRestarts()).isEqualTo(2);
    }

    @Test
    void returnsTheEndOfARunToAWait() throws TimeoutException, InterruptedException {
      start();
      startProcess("web-1/main", RestartPolicy.RESTART_POLICY_ALWAYS, "exit", "3");

      Process exited = awaitEnd("web-1/main");

      assertThat(exited.getState()).isEqualTo(ProcessState.PROCESS_STATE_EXITED);
      assertThat(exited.getExitCode()).isEqualTo(3);
      assertThat(exited.getRestarts()).isZero();
      assertThat(awaitProcess("web-1/main", process -> process.getRestarts() == 1).getStartedAt().getSeconds())
          .isGreaterThanOrEqualTo(exited.getEndedAt().getSeconds());
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    void triesAStartThatFailsAgainAndCountsOnlyTheRunsThatStarted() throws IOException, TimeoutException,
        InterruptedException {
      Path program = Files.createSymbolicLink(folder.resolve("java"), new TestCommand().program());
      start();
      callForMessage(ProcessServiceGrpcClient.StartProcess, StartProcessRequest.newBuilder().setId("web-1/main")
          .setCommandLine(commandLine("exit", "3").toBuilder().setProgram(program.toString())).setRestartPolicy(
              RestartPolicy.RESTART_POLICY_ALWAYS)
          .build());
      awaitEnd("web-1/main");

      Files.delete(program);
      Thread.sleep(PAST_FIRST_DELAY_MILLIS);
      Files.createSymbolicLink(program, new TestCommand().program());

      assertThat(awaitProcess("web-1/main", process -> process.getRestarts() > 0).getRestarts()).isEqualTo(1);
    }
  }

  @Nested
  class Never {

    @Test
    void leavesAProcessThatExitedAsItIs() throws TimeoutException, InterruptedException {
      start();
      startProcess("web-1/main", RestartPolicy.RESTART_POLICY_NEVER, "exit", "3");
      Process exited = awaitEnd("web-1/main");

      Thread.sleep(PAST_FIRST_DELAY_MILLIS);

      assertThat(listProcesses()).containsExactly(exited);
      assertThat(exited.getRestarts()).isZero();
    }
  }

  @Nested
  class OnFailure {

    @Test
    void startsAProcessAgainThatExitsWithACodeOtherThanZero() throws TimeoutException, InterruptedException {
      start();

      startProcess("web-1/main", RestartPolicy.RESTART_POLICY_ON_FAILURE, "exit", "3");

      assertThat(awaitProcess("web-1/main", process -> process.getRestarts() == 1).getRestarts()).isEqualTo(1);
    }

    @Test
    void leavesAProcessThatExitsWithZeroAsItIs() throws TimeoutException, InterruptedException {
      start();
      startProcess("web-1/main", RestartPolicy.RESTART_POLICY_ON_FAILURE, "exit", "0");
      Process exited = awaitEnd("web-1/main");

      Thread.sleep(PAST_FIRST_DELAY_MILLIS);

      assertThat(listProcesses()).containsExactly(exited);
    }

    @Test
    void keepsStartingAProcessThatKeepsFailing() throws TimeoutException, InterruptedException {
      start();

      startProcess("web-1/main", RestartPolicy.RESTART_POLICY_ON_FAILURE, "exit", "1");

      Process failed = awaitProcess("web-1/main", process -> process.getRestarts() == 2 && process
          .getState() == ProcessState.PROCESS_STATE_EXITED);
      assertThat(failed.getExitCode()).isEqualTo(1);
    }
  }

  @Nested
  class End {

    @Test
    void endsTheRestartsOnAStopDuringTheDelay() throws TimeoutException, InterruptedException {
      start();
      startProcess("web-1/main", RestartPolicy.RESTART_POLICY_ALWAYS, "exit", "3");
      Process exited = awaitEnd("web-1/main");

      Process stopped = stopProcess("web-1/main");
      Thread.sleep(PAST_FIRST_DELAY_MILLIS);

      assertThat(stopped).isEqualTo(exited);
      assertThat(listProcesses()).containsExactly(exited);
    }

    @Test
    void endsTheRestartsOnAStopOfARun() throws TimeoutException, InterruptedException {
      start();
      startProcess("web-1/main", RestartPolicy.RESTART_POLICY_ON_FAILURE, "sleep");

      Process stopped = stopProcess("web-1/main");
      Thread.sleep(PAST_FIRST_DELAY_MILLIS);

      assertThat(stopped.getState()).isEqualTo(ProcessState.PROCESS_STATE_EXITED);
      assertThat(stopped.getExitCode()).isNotZero();
      assertThat(listProcesses()).containsExactly(stopped);
    }

    @Test
    void endsTheRestartsOnARemovalDuringTheDelay() throws TimeoutException, InterruptedException, IOException {
      start();
      startProcess("web-1/main", RestartPolicy.RESTART_POLICY_ALWAYS, "exit", "3");
      awaitEnd("web-1/main");

      callForMessage(ProcessServiceGrpcClient.RemoveProcess, RemoveProcessRequest.newBuilder().setId("web-1/main")
          .build());
      Thread.sleep(PAST_FIRST_DELAY_MILLIS);

      assertThat(listProcesses()).isEmpty();
      try (Stream<Path> folders = Files.list(dataDirectory.resolve("processes"))) {
        assertThat(folders).isEmpty();
      }
    }

    @Test
    void runsANewStartDuringTheDelayAtOnceByItsOwnPolicy() throws TimeoutException, InterruptedException {
      start();
      startProcess("web-1/main", RestartPolicy.RESTART_POLICY_ALWAYS, "exit", "3");
      awaitEnd("web-1/main");

      Process started = startProcess("web-1/main", RestartPolicy.RESTART_POLICY_NEVER, "exit", "4");
      Process exited = awaitEnd("web-1/main");
      Thread.sleep(PAST_FIRST_DELAY_MILLIS);

      assertThat(started.getRestarts()).isZero();
      assertThat(exited.getExitCode()).isEqualTo(4);
      assertThat(listProcesses()).containsExactly(exited);
    }

    @Test
    void endsTheRestartsOnANewStartThatFails() throws TimeoutException, InterruptedException {
      start();
      startProcess("web-1/main", RestartPolicy.RESTART_POLICY_ALWAYS, "exit", "3");
      Process exited = awaitEnd("web-1/main");

      Answer<Process> answer = call(ProcessServiceGrpcClient.StartProcess, StartProcessRequest.newBuilder().setId(
          "web-1/main").setCommandLine(commandLine("exit", "4").toBuilder().setProgram("java")).setRestartPolicy(
              RestartPolicy.RESTART_POLICY_ALWAYS)
          .build());
      Thread.sleep(PAST_FIRST_DELAY_MILLIS);

      assertStatus(answer, GrpcStatus.INVALID_ARGUMENT, "Program 'java' is not an absolute path.");
      assertThat(listProcesses()).containsExactly(exited);
    }

    @Test
    void startsNoProcessOfACallerAgainOnceTheSupervisorRestarted() throws TimeoutException, InterruptedException {
      start();
      startProcess("web-1/main", RestartPolicy.RESTART_POLICY_ALWAYS, "sleep");

      restart();
      Process stopped = awaitEnd("web-1/main");
      Thread.sleep(PAST_FIRST_DELAY_MILLIS);

      assertThat(stopped.getState()).isEqualTo(ProcessState.PROCESS_STATE_EXITED);
      assertThat(stopped.getRestarts()).isZero();
      assertThat(listProcesses()).containsExactly(stopped);
    }
  }

  @Nested
  class Refuse {

    @Test
    void refusesARequestWithoutARestartPolicyAndKeepsNothing() throws TimeoutException, IOException {
      start();

      Answer<Process> answer = call(ProcessServiceGrpcClient.StartProcess, StartProcessRequest.newBuilder().setId(
          "web-1/main").setCommandLine(commandLine("exit", "0")).build());

      assertStatus(answer, GrpcStatus.INVALID_ARGUMENT, "The request has no restart policy.");
      assertThat(listProcesses()).isEmpty();
      try (Stream<Path> folders = Files.list(dataDirectory.resolve("processes"))) {
        assertThat(folders).isEmpty();
      }
    }

    @Test
    void refusesARestartPolicyItDoesNotKnow() throws TimeoutException {
      start();

      Answer<Process> answer = call(ProcessServiceGrpcClient.StartProcess, StartProcessRequest.newBuilder().setId(
          "web-1/main").setCommandLine(commandLine("exit", "0")).setRestartPolicyValue(9).build());

      assertStatus(answer, GrpcStatus.INVALID_ARGUMENT, "The request has restart policy 9, which the supervisor "
          + "does not know.");
    }

    @Test
    void startsAnIdAgainAfterARefusedRequest() throws TimeoutException {
      start();
      call(ProcessServiceGrpcClient.StartProcess, StartProcessRequest.newBuilder().setId("web-1/main")
          .setCommandLine(commandLine("exit", "0")).build());

      Process started = startProcess("web-1/main", RestartPolicy.RESTART_POLICY_NEVER, "exit", "0");

      assertThat(started.getState()).isEqualTo(ProcessState.PROCESS_STATE_RUNNING);
    }
  }

  private Process stopProcess(String id) throws TimeoutException {
    return callForMessage(ProcessServiceGrpcClient.StopProcess, StopProcessRequest.newBuilder().setId(id).setTimeout(
        Duration.newBuilder().setSeconds(5)).build());
  }
}
