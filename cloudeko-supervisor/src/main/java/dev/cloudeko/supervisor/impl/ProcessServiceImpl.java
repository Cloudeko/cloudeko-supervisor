package dev.cloudeko.supervisor.impl;

import dev.cloudeko.supervisor.api.v1.GetStatusRequest;
import dev.cloudeko.supervisor.api.v1.GetStatusResponse;
import dev.cloudeko.supervisor.api.v1.ListProcessesRequest;
import dev.cloudeko.supervisor.api.v1.ListProcessesResponse;
import dev.cloudeko.supervisor.api.v1.Process;
import dev.cloudeko.supervisor.api.v1.ProcessServiceService;
import dev.cloudeko.supervisor.api.v1.ProcessState;
import dev.cloudeko.supervisor.api.v1.RemoveProcessRequest;
import dev.cloudeko.supervisor.api.v1.RemoveProcessResponse;
import dev.cloudeko.supervisor.api.v1.StartProcessRequest;
import dev.cloudeko.supervisor.api.v1.StopProcessRequest;
import dev.cloudeko.supervisor.api.v1.TailLogsRequest;
import dev.cloudeko.supervisor.api.v1.TailLogsResponse;
import dev.cloudeko.supervisor.api.v1.WaitProcessRequest;
import dev.cloudeko.supervisor.process.internal.ProcessStore;
import io.vertx.core.Future;
import io.vertx.core.streams.Pipe;
import io.vertx.core.streams.WriteStream;
import io.vertx.grpc.common.GrpcStatus;
import io.vertx.grpc.server.GrpcServerResponse;
import io.vertx.grpc.server.StatusException;
import java.util.List;

/**
 * The calls of {@code cloudeko.supervisor.v1.ProcessService} over a {@link ProcessStore}. A failure becomes a gRPC
 * status with its message: {@code INVALID_ARGUMENT} for an {@link IllegalArgumentException}, the status of a
 * {@link StatusException}, and {@code INTERNAL} for any other failure, such as a record that cannot be written.
 */
final class ProcessServiceImpl extends ProcessServiceService {

  private final ProcessStore store;

  ProcessServiceImpl(ProcessStore store) {
    this.store = store;
  }

  @Override
  public Future<GetStatusResponse> getStatus(GetStatusRequest request) {
    List<Process> processes = store.list();
    long running = processes.stream().filter(process -> process.getState() == ProcessState.PROCESS_STATE_RUNNING)
        .count();
    return Future.succeededFuture(GetStatusResponse.newBuilder().setVersion(Version.VERSION)
        .setRunningProcesses((int) running).setExitedProcesses((int) (processes.size() - running)).build());
  }

  @Override
  public Future<Process> startProcess(StartProcessRequest request) {
    return store.start(request).recover(this::failWithStatus);
  }

  @Override
  public Future<Process> waitProcess(WaitProcessRequest request) {
    return store.awaitEnd(request.getId()).recover(this::failWithStatus);
  }

  @Override
  public Future<Process> stopProcess(StopProcessRequest request) {
    return store.stop(request).recover(this::failWithStatus);
  }

  @Override
  public Future<ListProcessesResponse> listProcesses(ListProcessesRequest request) {
    return Future.succeededFuture(ListProcessesResponse.newBuilder().addAllProcesses(store.list()).build());
  }

  @Override
  public Future<RemoveProcessResponse> removeProcess(RemoveProcessRequest request) {
    return store.remove(request.getId()).map(RemoveProcessResponse.getDefaultInstance()).recover(this::failWithStatus);
  }

  @Override
  protected void tailLogs(TailLogsRequest request, WriteStream<TailLogsResponse> response) {
    GrpcServerResponse<?, TailLogsResponse> call = (GrpcServerResponse<?, TailLogsResponse>) response;
    store.tail(request).onSuccess(stream -> {
      Pipe<TailLogsResponse> pipe = stream.pipe().endOnFailure(false);
      call.exceptionHandler(_ -> pipe.close());
      pipe.to(call).onFailure(failure -> {
        if (!call.isCancelled()) {
          failWithStatus(failure).onFailure(call::fail);
        }
      });
    }).onFailure(failure -> failWithStatus(failure).onFailure(call::fail));
  }

  private <T> Future<T> failWithStatus(Throwable failure) {
    return Future.failedFuture(switch (failure) {
      case StatusException status -> status;
      case IllegalArgumentException _ -> new StatusException(GrpcStatus.INVALID_ARGUMENT, failure.getMessage());
      default -> new StatusException(GrpcStatus.INTERNAL, failure.getMessage());
    });
  }
}
