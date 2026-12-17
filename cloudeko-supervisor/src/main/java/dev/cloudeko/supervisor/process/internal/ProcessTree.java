package dev.cloudeko.supervisor.process.internal;

import dev.cloudeko.supervisor.api.v1.CommandLine;
import dev.cloudeko.supervisor.logging.internal.LogSink;
import dev.cloudeko.supervisor.process.impl.ProcessTreeImpl;
import io.vertx.core.Future;
import io.vertx.core.Vertx;
import java.time.Duration;
import java.util.List;

/**
 * A program and the processes it starts, found through {@link ProcessHandle#descendants()} on every platform: it
 * starts, it reports its exit, and it stops. It never starts again, and never decides anything.
 *
 * <p>
 * Its stdout and stderr are cut into lines, which go to each of its sinks, and the sinks end once both streams ended. The tree exists only once
 * its program runs, so its handle and its exit are there from the start.
 *
 * <p>
 * A process whose parent exited before it is no longer a descendant, so a stop does not reach it. A process group or
 * a Job Object would.
 *
 * @apiNote The supervisor starts the tree of a process and waits for its exit:
 *
 * <pre>{@code
 * ProcessTree.create(vertx, commandLine, sinks)
 *     .compose(ProcessTree::exit)
 *     .onSuccess(exit -> LOGGER.log(Level.INFO, "Exited with code " + exit.code() + " at " + exit.time() + "."));
 * }</pre>
 */
public interface ProcessTree {

  /**
   * Starts a program with the environment and the working folder of its command line.
   *
   * @param vertx the Vert.x instance
   * @param commandLine the program, its arguments, its environment and its working folder, both absolute paths
   * @param sinks the sinks of the lines of the program's stdout and stderr
   * @return the tree once its program runs, or a failure when the program cannot be started
   */
  static Future<ProcessTree> create(Vertx vertx, CommandLine commandLine, List<LogSink> sinks) {
    return ProcessTreeImpl.create(vertx, commandLine, sinks);
  }

  /**
   * @return what finds the program again, also after the supervisor stopped
   */
  ProcessTreeHandle handle();

  /**
   * @return the exit of the program, once it exited and its sinks ended
   */
  Future<ProcessExit> exit();

  /**
   * Stops the program and every process it started, as {@link ProcessTreeHandle#stop(Vertx, Duration)} does.
   *
   * @param timeout how long the program may take to stop by itself
   * @return done once every process of the tree exited and the sinks ended
   */
  Future<Void> stop(Duration timeout);
}
