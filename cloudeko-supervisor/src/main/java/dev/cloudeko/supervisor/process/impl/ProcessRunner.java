package dev.cloudeko.supervisor.process.impl;

import dev.cloudeko.supervisor.api.v1.Process;
import dev.cloudeko.supervisor.api.v1.StartProcessRequest;
import io.vertx.core.Future;
import io.vertx.core.Vertx;
import io.vertx.grpc.server.StatusException;
import java.time.Duration;

/**
 * Starts one process again by the restart policy of its request: each time it exits, as the policy says, and each time
 * a start of it again fails, after a delay of 1 s that doubles to 1 min. A run of 1 min or longer sets the delay back to
 * 1 s. It never gives up, and starts nothing once it is closed. It logs each exit it follows with a start, and each
 * start that fails, never the arguments or the environment.
 */
final class ProcessRunner {

  private static final System.Logger LOGGER = System.getLogger(ProcessRunner.class.getName());
  private static final Duration FIRST_DELAY = Duration.ofSeconds(1);
  private static final Duration MAX_DELAY = Duration.ofMinutes(1);

  private final Vertx vertx;
  private final ProcessStoreImpl store;
  private final StartProcessRequest request;
  private Duration delay = FIRST_DELAY;
  private long timerId = -1;
  private boolean isClosed;

  ProcessRunner(Vertx vertx, ProcessStoreImpl store, StartProcessRequest request) {
    this.vertx = vertx;
    this.store = store;
    this.request = request;
  }

  StartProcessRequest request() {
    return request;
  }

  /**
   * Starts the process, and tries again after the delay when it cannot start.
   *
   * @param restarts how many times it started again before this start
   * @return done once the process runs or cannot start, never a failure
   */
  Future<Void> start(int restarts) {
    return store.run(this, restarts).transform(started -> started.succeeded() ? Future.succeededFuture()
        : restartAfterFailure(started.cause(), restarts));
  }

  /**
   * Starts the process again after the delay when its policy says so for the run that ended.
   *
   * @param exited the record of the run
   * @return done once the start is set for later or left out, never a failure
   */
  Future<Void> restartAfterExit(Process exited) {
    boolean isRestarted = switch (request.getRestartPolicy()) {
      case RESTART_POLICY_ALWAYS -> true;
      case RESTART_POLICY_ON_FAILURE -> exited.getExitCode() != 0;
      default -> false;
    };
    if (isClosed || !isRestarted) {
      return Future.succeededFuture();
    }
    if (exited.getEndedAt().getSeconds() - exited.getStartedAt().getSeconds() >= MAX_DELAY.toSeconds()) {
      delay = FIRST_DELAY;
    }
    Duration next = delay;
    LOGGER.log(System.Logger.Level.WARNING, () -> "Process '" + request.getId() + "' exited with code " + exited
        .getExitCode() + ", and starts again in " + next.toSeconds() + " s.");
    return restartAfterDelay(exited.getRestarts() + 1);
  }

  /**
   * Starts nothing from now on: a start that waits for its delay is cancelled, and no exit is followed by a start.
   */
  void close() {
    isClosed = true;
    vertx.cancelTimer(timerId);
  }

  private Future<Void> restartAfterFailure(Throwable failure, int restarts) {
    if (isClosed) {
      return Future.succeededFuture();
    }
    Duration next = delay;
    LOGGER.log(System.Logger.Level.WARNING, () -> "Process '" + request.getId() + "' starts again in " + next
        .toSeconds() + " s: " + (failure instanceof StatusException status ? status.message() : failure.getMessage()));
    return restartAfterDelay(restarts);
  }

  private Future<Void> restartAfterDelay(int restarts) {
    timerId = vertx.setTimer(delay.toMillis(), _ -> start(restarts));
    delay = delay.multipliedBy(2).compareTo(MAX_DELAY) < 0 ? delay.multipliedBy(2) : MAX_DELAY;
    return Future.succeededFuture();
  }
}
