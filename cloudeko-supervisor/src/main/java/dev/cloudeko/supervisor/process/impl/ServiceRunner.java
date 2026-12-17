package dev.cloudeko.supervisor.process.impl;

import dev.cloudeko.supervisor.api.v1.Process;
import dev.cloudeko.supervisor.api.v1.StartProcessRequest;
import io.vertx.core.Future;
import io.vertx.core.Vertx;
import io.vertx.grpc.server.StatusException;
import java.time.Duration;

/**
 * Runs one service: it starts its process, and starts it again each time it exits or cannot start, after a delay of
 * 1 s that doubles to 1 min. A run of 1 min or longer sets the delay back to 1 s. It never gives up, and stops starting
 * the service once it is closed. It logs each exit and each start that fails, never the arguments or the environment.
 */
final class ServiceRunner {

  private static final System.Logger LOGGER = System.getLogger(ServiceRunner.class.getName());
  private static final Duration FIRST_DELAY = Duration.ofSeconds(1);
  private static final Duration MAX_DELAY = Duration.ofMinutes(1);

  private final Vertx vertx;
  private final ProcessStoreImpl store;
  private final StartProcessRequest request;
  private Duration delay = FIRST_DELAY;
  private long timerId = -1;
  private boolean isClosed;

  ServiceRunner(Vertx vertx, ProcessStoreImpl store, StartProcessRequest request) {
    this.vertx = vertx;
    this.store = store;
    this.request = request;
  }

  /**
   * Starts the process of the service, and starts it again once it ends.
   *
   * @return done once the process runs or cannot start, never a failure
   */
  Future<Void> start() {
    return store.run(request)
        .onSuccess(run -> run.end().onSuccess(this::restartAfterExit))
        .onFailure(this::restartAfterFailure)
        .transform(_ -> Future.succeededFuture());
  }

  /**
   * Stops starting the service: a start that waits for its delay is cancelled, and the next exit is not followed by a
   * start.
   */
  void close() {
    isClosed = true;
    vertx.cancelTimer(timerId);
  }

  private void restartAfterExit(Process exited) {
    if (isClosed) {
      return;
    }
    if (exited.getEndedAt().getSeconds() - exited.getStartedAt().getSeconds() >= MAX_DELAY.toSeconds()) {
      delay = FIRST_DELAY;
    }
    Duration next = delay;
    LOGGER.log(System.Logger.Level.WARNING, () -> "Service '" + request.getId() + "' exited with code " + exited
        .getExitCode() + ", and starts again in " + next.toSeconds() + " s.");
    restartAfterDelay();
  }

  private void restartAfterFailure(Throwable failure) {
    if (isClosed) {
      return;
    }
    Duration next = delay;
    LOGGER.log(System.Logger.Level.WARNING, () -> "Service '" + request.getId() + "' starts again in " + next
        .toSeconds() + " s: " + (failure instanceof StatusException status ? status.message() : failure.getMessage()));
    restartAfterDelay();
  }

  private void restartAfterDelay() {
    timerId = vertx.setTimer(delay.toMillis(), _ -> start());
    delay = delay.multipliedBy(2).compareTo(MAX_DELAY) < 0 ? delay.multipliedBy(2) : MAX_DELAY;
  }
}
