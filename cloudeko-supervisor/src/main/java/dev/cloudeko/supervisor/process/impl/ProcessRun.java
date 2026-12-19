package dev.cloudeko.supervisor.process.impl;

import dev.cloudeko.supervisor.api.v1.CommandLine;
import dev.cloudeko.supervisor.api.v1.LogStream;
import dev.cloudeko.supervisor.api.v1.Process;
import dev.cloudeko.supervisor.api.v1.RestartPolicy;
import dev.cloudeko.supervisor.api.v1.StartProcessRequest;
import dev.cloudeko.supervisor.logging.internal.Journal;
import dev.cloudeko.supervisor.logging.internal.SystemLoggerSink;
import dev.cloudeko.supervisor.process.internal.ProcessTree;
import io.vertx.core.Future;
import io.vertx.core.Vertx;
import io.vertx.grpc.common.GrpcStatus;
import io.vertx.grpc.server.StatusException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Set;

/**
 * The last run of a process: its folder and its record, {@link Running} while its program runs, and {@link Ended}
 * once it no longer runs.
 */
sealed interface ProcessRun {

  /**
   * @return the folder of its record and its journal
   */
  ProcessFolder folder();

  /**
   * @return its record
   */
  Process process();

  /**
   * @return its record once it no longer runs
   */
  Future<Process> end();

  /**
   * Stops the run when it runs, as {@link ProcessTree#stop(Duration)} does.
   *
   * @param timeout how long the program may take to stop by itself
   * @return its record once it no longer runs
   */
  Future<Process> stop(Duration timeout);

  /**
   * Starts a run: it opens the journal, starts the tree, and writes the record once the program runs and again once
   * it exited. A run that cannot start ends its journal.
   *
   * @param restarts how many times the process started again before this run
   * @return the run, whose record is {@code RUNNING}. A failure is an {@link IllegalArgumentException} when the
   * request has no restart policy, a path of the command line is not absolute or a logged stream is unspecified, and
   * {@code FAILED_PRECONDITION} when the program cannot start.
   */
  static Future<ProcessRun> create(Vertx vertx, ProcessFolder folder, StartProcessRequest request, int restarts) {
    RestartPolicy policy = request.getRestartPolicy();
    if (policy == RestartPolicy.RESTART_POLICY_UNSPECIFIED || policy == RestartPolicy.UNRECOGNIZED) {
      return Future.failedFuture(new IllegalArgumentException(policy == RestartPolicy.UNRECOGNIZED
          ? "The request has restart policy " + request.getRestartPolicyValue() + ", which the supervisor does not "
              + "know."
          : "The request has no restart policy."));
    }
    CommandLine commandLine = request.getCommandLine();
    if (!Path.of(commandLine.getProgram()).isAbsolute()) {
      return Future.failedFuture(new IllegalArgumentException("Program '" + commandLine.getProgram()
          + "' is not an absolute path."));
    }
    if (!Path.of(commandLine.getWorkingFolder()).isAbsolute()) {
      return Future.failedFuture(new IllegalArgumentException("Working folder '" + commandLine.getWorkingFolder()
          + "' is not an absolute path."));
    }
    Set<LogStream> logged = Set.copyOf(request.getLoggedStreamsList());
    if (!Set.of(LogStream.LOG_STREAM_STDOUT, LogStream.LOG_STREAM_STDERR).containsAll(logged)) {
      return Future.failedFuture(new IllegalArgumentException("The request names an unspecified stream."));
    }
    return Journal.create(vertx, folder.path()).open()
        .compose(journal -> ProcessTree.create(vertx, commandLine, logged.isEmpty() ? List.of(journal)
            : List.of(journal, new SystemLoggerSink(request.getId(), logged)))
            .recover(failure -> journal.end().transform(_ -> Future.failedFuture(new StatusException(
                GrpcStatus.FAILED_PRECONDITION, "Process '" + request.getId() + "' cannot start: " + failure
                    .getMessage())))))
        .compose(tree -> folder.writeRunning(request.getId(), tree.handle(), restarts)
            .recover(failure -> tree.stop(Duration.ZERO).transform(_ -> Future.failedFuture(failure)))
            .map(running -> new Running(folder, running, tree, tree.exit().compose(exit -> folder.writeExit(
                running, exit)))));
  }

  /**
   * A run whose program runs.
   *
   * @param folder the folder of its record and its journal
   * @param process its record, {@code RUNNING}
   * @param tree its tree
   * @param end its record, {@code EXITED}, once its program exited and the record is written
   */
  record Running(ProcessFolder folder, Process process, ProcessTree tree, Future<Process> end) implements ProcessRun {

    @Override
    public Future<Process> stop(Duration timeout) {
      return tree.stop(timeout).compose(_ -> end);
    }
  }

  /**
   * A run whose program no longer runs.
   *
   * @param folder the folder of its record and its journal
   * @param process its record
   */
  record Ended(ProcessFolder folder, Process process) implements ProcessRun {

    @Override
    public Future<Process> end() {
      return Future.succeededFuture(process);
    }

    @Override
    public Future<Process> stop(Duration timeout) {
      return end();
    }
  }
}
