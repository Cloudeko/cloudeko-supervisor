package dev.cloudeko.supervisor.process.internal;

import io.vertx.core.Context;
import io.vertx.core.Future;
import io.vertx.core.Vertx;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

/**
 * What finds a started program again, also after the supervisor stopped: its PID and the time it started. The PID alone is
 * not enough, since the system gives it to another process once the program exited.
 *
 * @param pid the program's PID
 * @param startTime when the program started, as {@link ProcessHandle.Info#startInstant()} has it
 */
public record ProcessTreeHandle(long pid, Instant startTime) {

  public ProcessTreeHandle {
    Objects.requireNonNull(startTime, "startTime");
  }

  /**
   * Reads the handle of a running process.
   *
   * @param process the process
   * @return its handle
   * @throws IllegalStateException when the system does not tell when the process started
   */
  public static ProcessTreeHandle create(ProcessHandle process) {
    return new ProcessTreeHandle(process.pid(), process.info().startInstant().orElseThrow(
        () -> new IllegalStateException("Process " + process.pid() + " has no start time.")));
  }

  /**
   * @return the program, when a process with its PID runs and started at its start time
   */
  public Optional<ProcessHandle> find() {
    return ProcessHandle.of(pid).filter(process -> process.info().startInstant().filter(startTime::equals)
        .isPresent());
  }

  /**
   * Asks the program to stop, with {@code SIGTERM} on Linux and macOS, and kills it and every process it started once
   * it exited or the timeout passed. Windows has no {@code SIGTERM}, so there the program is killed at once. Nothing
   * is stopped when {@link #find()} finds no program.
   *
   * @param vertx the Vert.x instance
   * @param timeout how long the program may take to stop by itself
   * @return done once every process of the tree exited
   */
  public Future<Void> stop(Vertx vertx, Duration timeout) {
    Context context = vertx.getOrCreateContext();
    return vertx.<List<ProcessHandle>> executeBlocking(() -> find().map(program -> {
      List<ProcessHandle> tree = Stream.concat(Stream.of(program), program.descendants()).toList();
      program.destroy();
      return tree;
    }).orElse(List.of())).compose(tree -> tree.isEmpty()
        ? Future.succeededFuture()
        : Future.fromCompletionStage(tree.getFirst().onExit(), context)
            .timeout(timeout)
            .otherwiseEmpty()
            .compose(_ -> vertx.executeBlocking(() -> kill(tree)))
            .compose(killed -> Future.join(killed.stream().map(process -> Future.fromCompletionStage(process
                .onExit(), context)).toList()))
            .mapEmpty());
  }

  private List<ProcessHandle> kill(List<ProcessHandle> tree) {
    Set<ProcessHandle> processes = new LinkedHashSet<>();
    tree.forEach(process -> {
      processes.add(process);
      process.descendants().forEach(processes::add);
    });
    processes.forEach(ProcessHandle::destroyForcibly);
    return List.copyOf(processes);
  }
}
