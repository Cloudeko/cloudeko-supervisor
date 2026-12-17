package dev.cloudeko.supervisor.impl;

import dev.cloudeko.supervisor.Supervisor;
import dev.cloudeko.supervisor.api.v1.ProcessServiceGrpcService;
import dev.cloudeko.supervisor.process.internal.ProcessStore;
import dev.cloudeko.supervisor.process.internal.ServicesFile;
import io.vertx.core.Context;
import io.vertx.core.Future;
import io.vertx.core.Vertx;
import io.vertx.core.file.FileSystem;
import io.vertx.core.file.FileSystemException;
import io.vertx.core.net.SocketAddress;
import io.vertx.grpc.server.GrpcServer;
import java.net.SocketException;
import java.nio.file.Path;
import java.util.Objects;

/**
 * The {@link Supervisor} over a {@link ProcessStore} in {@code processes/} of the data folder, with the services of a
 * {@link ServicesFile}, and a Vert.x gRPC server on a Unix domain socket.
 */
public final class SupervisorImpl implements Supervisor {

  private static final System.Logger LOGGER = System.getLogger(SupervisorImpl.class.getName());

  private final ServicesFile servicesFile;
  private final Path dataDirectory;
  private final Path socket;
  private ProcessStore store;

  public SupervisorImpl(Path servicesFile, Path dataDirectory, Path socket) {
    this.servicesFile = new ServicesFile(Objects.requireNonNull(servicesFile, "servicesFile"));
    this.dataDirectory = Objects.requireNonNull(dataDirectory, "dataDirectory");
    this.socket = Objects.requireNonNull(socket, "socket");
  }

  @Override
  public Future<?> deploy(Context context) {
    Vertx vertx = context.owner();
    FileSystem fileSystem = vertx.fileSystem();
    return servicesFile.read(vertx).compose(services -> {
      ProcessStore created = ProcessStore.create(vertx, dataDirectory.resolve("processes"), services);
      return fileSystem.mkdirs(dataDirectory.toString())
          .recover(failure -> Future.failedFuture(new FileSystemException("Data folder '" + dataDirectory
              + "' cannot be created: " + failure.getMessage(), failure)))
          .compose(_ -> created.load())
          .onSuccess(_ -> store = created)
          .compose(_ -> fileSystem.exists(socket.toString())
              .compose(exists -> exists ? fileSystem.delete(socket.toString()) : Future.succeededFuture())
              .compose(_ -> vertx.createHttpServer()
                  .requestHandler(GrpcServer.server(vertx).addService(ProcessServiceGrpcService.of(
                      new ProcessServiceImpl(created))))
                  .listen(SocketAddress.domainSocketAddress(socket.toString())))
              .recover(failure -> Future.failedFuture(new SocketException("Socket '" + socket
                  + "' cannot be opened: " + failure.getMessage(), failure))))
          .onSuccess(_ -> LOGGER.log(System.Logger.Level.INFO, () -> "The supervisor listens on '" + socket + "'."))
          .compose(_ -> created.startServices());
    });
  }

  @Override
  public Future<?> undeploy(Context context) {
    return store == null ? Future.succeededFuture() : store.close();
  }
}
