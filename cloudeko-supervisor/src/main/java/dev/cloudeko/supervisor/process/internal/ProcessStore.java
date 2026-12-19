package dev.cloudeko.supervisor.process.internal;

import dev.cloudeko.supervisor.api.v1.Process;
import dev.cloudeko.supervisor.api.v1.StartProcessRequest;
import dev.cloudeko.supervisor.api.v1.StopProcessRequest;
import dev.cloudeko.supervisor.api.v1.TailLogsRequest;
import dev.cloudeko.supervisor.api.v1.TailLogsResponse;
import dev.cloudeko.supervisor.process.impl.ProcessStoreImpl;
import io.vertx.core.Future;
import io.vertx.core.Vertx;
import io.vertx.core.streams.ReadStream;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

/**
 * Every process the supervisor keeps, by its ID: the tree of each that runs, and the record and the output of each,
 * in a folder of its own in {@code processes/}. A process is a service's or a caller's. It runs the process of each
 * service, whose ID is the name of the service, and starts it again each time it exits. It starts the process of a
 * caller again as the restart policy of its start says, until the process is stopped, removed or started anew.
 *
 * <p>
 * A failure that the caller made is an {@link IllegalArgumentException}, and a process in the wrong state or with
 * an ID that names none is a {@link io.vertx.grpc.server.StatusException} with its gRPC status. Its methods are called
 * on the context it was created on.
 */
public interface ProcessStore {

  /**
   * @param vertx the Vert.x instance
   * @param folder the folder of the processes, {@code processes/} of the data folder
   * @param services the request that starts the process of each service, in the order they start, as
   * {@link ServicesFile#read} returns them
   * @return the store, empty until {@link #load()}
   */
  static ProcessStore create(Vertx vertx, Path folder, List<StartProcessRequest> services) {
    return new ProcessStoreImpl(vertx, folder, services);
  }

  /**
   * Creates the folder when it is missing, and reads the record of each process. A process whose record says it runs
   * ran when the supervisor stopped without stopping it: it stops what still runs of it at once, and keeps it as
   * {@code LOST}. It deletes a folder without a record, which a start that the stop cut off leaves.
   *
   * @return done once every process is read, or a failure naming a record that cannot be read, or an
   * {@link IllegalArgumentException} naming a service whose name is not a process ID, before it reads any
   */
  Future<Void> load();

  /**
   * Starts the process of each service, in order, without waiting for one to be ready before the next. A service
   * whose process cannot start is tried again, as one that exits is.
   *
   * @return done once each process runs or failed to start, never a failure
   */
  Future<Void> startServices();

  /**
   * Starts the program of a request, as the process of its ID, and writes its record before it returns it. The next
   * run of a process that does not run appends to its output. The start ends the restarts of the run before, even
   * when it fails, and is not tried again when it fails.
   *
   * @return the process, {@code RUNNING}, {@code ALREADY_EXISTS} when the process runs or is a service, or
   * {@code UNAVAILABLE} once the store closes
   */
  Future<Process> start(StartProcessRequest request);

  /**
   * @return the process once it no longer runs
   */
  Future<Process> awaitEnd(String id);

  /**
   * Ends the restarts of a process, and stops it when it runs, as {@link ProcessTree#stop(Duration)} does, with the
   * timeout of the request. A start of it that began is waited for, and its run stopped.
   *
   * @return the process once it no longer runs, an {@link IllegalArgumentException} when the request has no
   * timeout or a negative one, or {@code FAILED_PRECONDITION} when the process is a service
   */
  Future<Process> stop(StopProcessRequest request);

  /**
   * @return every process, sorted by ID
   */
  List<Process> list();

  /**
   * Forgets a process that does not run, ends its restarts, and deletes its folder.
   *
   * @return done once its folder is deleted, or {@code FAILED_PRECONDITION} when it runs or is a service
   */
  Future<Void> remove(String id);

  /**
   * Streams the journal of a process, as {@link dev.cloudeko.supervisor.logging.internal.Journal#tail} does, following
   * it until the process is no longer running.
   *
   * @return the stream, or {@code NOT_FOUND} when the process does not exist
   */
  Future<ReadStream<TailLogsResponse>> tail(TailLogsRequest request);

  /**
   * Refuses every start from now on, starts no process again, waits for the starts that began, and stops every
   * process that runs: those of callers first, then each service, in the reverse of their order.
   *
   * @return done once no process runs
   */
  Future<Void> close();
}
