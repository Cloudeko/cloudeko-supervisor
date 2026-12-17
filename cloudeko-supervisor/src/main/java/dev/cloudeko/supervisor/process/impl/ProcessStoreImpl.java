package dev.cloudeko.supervisor.process.impl;

import dev.cloudeko.supervisor.api.v1.Process;
import dev.cloudeko.supervisor.api.v1.StartProcessRequest;
import dev.cloudeko.supervisor.api.v1.StopProcessRequest;
import dev.cloudeko.supervisor.api.v1.TailLogsRequest;
import dev.cloudeko.supervisor.api.v1.TailLogsResponse;
import dev.cloudeko.supervisor.logging.internal.Journal;
import dev.cloudeko.supervisor.process.internal.ProcessStore;
import io.vertx.core.Future;
import io.vertx.core.Vertx;
import io.vertx.core.streams.ReadStream;
import io.vertx.grpc.common.GrpcStatus;
import io.vertx.grpc.server.StatusException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * The {@link ProcessStore} of the supervisor: the last {@link ProcessRun} of each ID, each in a {@link ProcessFolder} in
 * {@code processes/}, and a {@link ServiceRunner} for each service.
 */
public final class ProcessStoreImpl implements ProcessStore {

  private static final Pattern ID_PATTERN = Pattern.compile(
      "[A-Za-z0-9][A-Za-z0-9._-]{0,62}(?:/[A-Za-z0-9][A-Za-z0-9._-]{0,62})*+");
  private static final int MAX_ID_LENGTH = 253;
  private static final String ID_RULE = "names of 1 to 63 letters, digits, '.', '_' and '-', each starting with a "
      + "letter or a digit, joined by '/', at most " + MAX_ID_LENGTH + " in all.";
  private static final Duration CLOSE_TIMEOUT = Duration.ofSeconds(10);

  private final Vertx vertx;
  private final Path folder;
  private final Map<String, ProcessRun> runById = new TreeMap<>();
  private final Map<String, Future<?>> startingById = new HashMap<>();
  private final LinkedHashMap<String, ServiceRunner> runnerByName = new LinkedHashMap<>();
  private boolean isClosed;

  public ProcessStoreImpl(Vertx vertx, Path folder, List<StartProcessRequest> services) {
    this.vertx = Objects.requireNonNull(vertx, "vertx");
    this.folder = Objects.requireNonNull(folder, "folder");
    services.forEach(service -> runnerByName.put(service.getId(), new ServiceRunner(vertx, this, service)));
  }

  @Override
  public Future<Void> load() {
    for (String name : runnerByName.keySet()) {
      if (name.length() > MAX_ID_LENGTH || !ID_PATTERN.matcher(name).matches()) {
        return Future.failedFuture(new IllegalArgumentException("Service '" + name + "' is not a process ID: "
            + ID_RULE));
      }
    }
    return vertx.fileSystem().mkdirs(folder.toString())
        .compose(_ -> vertx.fileSystem().readDir(folder.toString()))
        .compose(paths -> Future.all(paths.stream().map(path -> {
          ProcessFolder processFolder = new ProcessFolder(vertx, Path.of(path));
          return processFolder.load().onSuccess(loaded -> loaded.ifPresent(process -> runById.put(process.getId(),
              new ProcessRun.Ended(processFolder, process))));
        }).toList()))
        .mapEmpty();
  }

  @Override
  public Future<Void> startServices() {
    Future<Void> started = Future.succeededFuture();
    for (ServiceRunner runner : runnerByName.values()) {
      started = started.compose(_ -> runner.start());
    }
    return started;
  }

  @Override
  public Future<Process> start(StartProcessRequest request) {
    String id = request.getId();
    if (id.length() > MAX_ID_LENGTH || !ID_PATTERN.matcher(id).matches()) {
      return Future.failedFuture(new IllegalArgumentException("'" + id + "' is not a process ID: " + ID_RULE));
    }
    if (runnerByName.containsKey(id)) {
      return Future.failedFuture(new StatusException(GrpcStatus.ALREADY_EXISTS, "Process '" + id
          + "' is a service."));
    }
    return run(request).map(ProcessRun::process);
  }

  /**
   * Starts the program of a request, as the process of its ID, whether a caller or a service asks.
   *
   * @return the run, or {@code UNAVAILABLE} once the store closes, and {@code ALREADY_EXISTS} when the process runs
   */
  Future<ProcessRun> run(StartProcessRequest request) {
    String id = request.getId();
    if (isClosed) {
      return Future.failedFuture(new StatusException(GrpcStatus.UNAVAILABLE, "The supervisor stops."));
    }
    ProcessRun last = runById.get(id);
    if (startingById.containsKey(id) || last instanceof ProcessRun.Running) {
      return Future.failedFuture(new StatusException(GrpcStatus.ALREADY_EXISTS, "Process '" + id + "' runs."));
    }
    ProcessFolder processFolder = last != null ? last.folder()
        : new ProcessFolder(vertx, folder.resolve(UUID.randomUUID().toString()));
    Future<ProcessRun> started = ProcessRun.create(vertx, processFolder, request)
        .onSuccess(run -> {
          runById.put(id, run);
          run.end().onSuccess(exited -> runById.put(id, new ProcessRun.Ended(processFolder, exited)));
        })
        .onFailure(_ -> {
          if (last == null) {
            processFolder.delete();
          }
        })
        .andThen(_ -> startingById.remove(id));
    startingById.put(id, started);
    return started;
  }

  @Override
  public Future<Process> awaitEnd(String id) {
    return find(id).compose(ProcessRun::end);
  }

  @Override
  public Future<Process> stop(StopProcessRequest request) {
    Duration timeout = Duration.ofSeconds(request.getTimeout().getSeconds(), request.getTimeout().getNanos());
    if (!request.hasTimeout() || timeout.isNegative()) {
      return Future.failedFuture(new IllegalArgumentException(request.hasTimeout() ? "The request has timeout "
          + timeout + "." : "The request has no timeout."));
    }
    return findOwnedByCaller(request.getId()).compose(run -> run.stop(timeout));
  }

  @Override
  public List<Process> list() {
    return runById.values().stream().map(ProcessRun::process).toList();
  }

  @Override
  public Future<Void> remove(String id) {
    return findOwnedByCaller(id).compose(run -> {
      if (run instanceof ProcessRun.Running || startingById.containsKey(id)) {
        return Future.failedFuture(new StatusException(GrpcStatus.FAILED_PRECONDITION, "Process '" + id
            + "' runs."));
      }
      runById.remove(id);
      return run.folder().delete();
    });
  }

  @Override
  public Future<ReadStream<TailLogsResponse>> tail(TailLogsRequest request) {
    return find(request.getId()).compose(run -> Journal.create(vertx, run.folder().path()).tail(request, run.end()));
  }

  @Override
  public Future<Void> close() {
    isClosed = true;
    runnerByName.values().forEach(ServiceRunner::close);
    Future<?> stopped = Future.join(List.copyOf(startingById.values()))
        .transform(_ -> Future.join(runById.entrySet().stream().filter(entry -> !runnerByName.containsKey(entry
            .getKey())).map(entry -> entry.getValue().stop(CLOSE_TIMEOUT)).toList()));
    for (String name : runnerByName.reversed().keySet()) {
      stopped = stopped.transform(_ -> runById.containsKey(name) ? runById.get(name).stop(CLOSE_TIMEOUT)
          : Future.succeededFuture());
    }
    return stopped.mapEmpty();
  }

  private Future<ProcessRun> findOwnedByCaller(String id) {
    return runnerByName.containsKey(id) ? Future.failedFuture(new StatusException(GrpcStatus.FAILED_PRECONDITION,
        "Process '" + id + "' is a service, which the supervisor runs.")) : find(id);
  }

  private Future<ProcessRun> find(String id) {
    ProcessRun run = runById.get(id);
    return run == null
        ? Future.failedFuture(new StatusException(GrpcStatus.NOT_FOUND, "Process '" + id + "' does not exist."))
        : Future.succeededFuture(run);
  }
}
