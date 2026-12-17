package dev.cloudeko.supervisor.process.impl;

import dev.cloudeko.supervisor.api.v1.CommandLine;
import dev.cloudeko.supervisor.logging.internal.LogSink;
import dev.cloudeko.supervisor.process.internal.ProcessExit;
import dev.cloudeko.supervisor.process.internal.ProcessTree;
import dev.cloudeko.supervisor.process.internal.ProcessTreeHandle;
import io.vertx.core.Context;
import io.vertx.core.Future;
import io.vertx.core.Vertx;
import java.io.File;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * A {@link ProcessTree} started with {@link ProcessBuilder}, whose output is a {@link ProcessOutput}.
 */
public final class ProcessTreeImpl implements ProcessTree {

  private final Vertx vertx;
  private final ProcessTreeHandle handle;
  private final Future<ProcessExit> exit;

  private ProcessTreeImpl(Vertx vertx, ProcessTreeHandle handle, Future<ProcessExit> exit) {
    this.vertx = vertx;
    this.handle = handle;
    this.exit = exit;
  }

  /**
   * Starts a program, as {@link ProcessTree#create} does. Starting it and reading its start time block, so both run
   * on a worker thread, one right after the other.
   *
   * @return the tree once its program runs, or a failure when the program cannot be started
   */
  public static Future<ProcessTree> create(Vertx vertx, CommandLine commandLine, List<LogSink> sinks) {
    Context context = vertx.getOrCreateContext();
    return vertx.executeBlocking(() -> {
      List<String> command = new ArrayList<>();
      command.add(commandLine.getProgram());
      command.addAll(commandLine.getArgumentsList());
      ProcessBuilder builder = new ProcessBuilder(command).directory(new File(commandLine.getWorkingFolder()));
      builder.environment().putAll(commandLine.getEnvironmentMap());
      Process program = builder.start();
      ProcessTreeHandle handle = new ProcessTreeHandle(program.toHandle());
      Future<Void> copied = new ProcessOutput(context, sinks).copy(program);
      Future<ProcessExit> exit = Future.fromCompletionStage(program.onExit(), context)
          .map(exited -> new ProcessExit(exited.exitValue(), Instant.now()))
          .compose(exited -> copied.transform(_ -> Future.succeededFuture(exited)));
      return new ProcessTreeImpl(vertx, handle, exit);
    });
  }

  @Override
  public ProcessTreeHandle handle() {
    return handle;
  }

  @Override
  public Future<ProcessExit> exit() {
    return exit;
  }

  @Override
  public Future<Void> stop(Duration timeout) {
    return handle.stop(vertx, timeout).compose(_ -> exit).mapEmpty();
  }
}
