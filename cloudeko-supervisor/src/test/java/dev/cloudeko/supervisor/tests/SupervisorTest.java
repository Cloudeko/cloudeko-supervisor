package dev.cloudeko.supervisor.tests;

import static org.assertj.core.api.Assertions.assertThat;

import dev.cloudeko.supervisor.Supervisor;
import dev.cloudeko.supervisor.api.v1.CommandLine;
import dev.cloudeko.supervisor.api.v1.ListProcessesRequest;
import dev.cloudeko.supervisor.api.v1.LogEntry;
import dev.cloudeko.supervisor.api.v1.LogStream;
import dev.cloudeko.supervisor.api.v1.Process;
import dev.cloudeko.supervisor.api.v1.ProcessServiceGrpcClient;
import dev.cloudeko.supervisor.api.v1.RestartPolicy;
import dev.cloudeko.supervisor.api.v1.StartProcessRequest;
import dev.cloudeko.supervisor.api.v1.TailLogsRequest;
import dev.cloudeko.supervisor.api.v1.TailLogsResponse;
import dev.cloudeko.supervisor.api.v1.WaitProcessRequest;
import io.vertx.core.Context;
import io.vertx.core.Future;
import io.vertx.core.Promise;
import io.vertx.core.net.SocketAddress;
import io.vertx.grpc.client.GrpcClient;
import io.vertx.grpc.client.GrpcClientRequest;
import io.vertx.grpc.client.GrpcClientResponse;
import io.vertx.grpc.common.GrpcStatus;
import io.vertx.grpc.common.ServiceMethod;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeoutException;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.io.TempDir;

abstract class SupervisorTest extends VertxTest {

  @TempDir
  protected Path folder;

  protected Path servicesFile;
  protected Path dataDirectory;
  protected Path socket;

  private String deploymentId;
  private GrpcClient client;
  private Context context;

  record Answer<T>(GrpcStatus status, String message, List<T> messages) {
  }

  @BeforeEach
  void createClient() throws IOException {
    folder = folder.toRealPath();
    servicesFile = Files.writeString(folder.resolve("services.yaml"), "{}\n");
    dataDirectory = folder.resolve("supervisor");
    socket = folder.resolve("supervisor.sock");
    client = GrpcClient.client(vertx);
    context = vertx.getOrCreateContext();
  }

  protected void start() throws TimeoutException {
    deploymentId = vertx.deployVerticle(Supervisor.create(servicesFile, dataDirectory, socket)).await(TIMEOUT);
  }

  protected void stop() throws TimeoutException {
    vertx.undeploy(deploymentId).await(TIMEOUT);
  }

  protected Future<Void> beginStop() {
    return vertx.undeploy(deploymentId);
  }

  protected void restart() throws TimeoutException {
    stop();
    start();
  }

  protected <Req, Resp> Answer<Resp> call(ServiceMethod<Resp, Req> method, Req request) throws TimeoutException {
    return onContext(() -> client.request(SocketAddress.domainSocketAddress(socket.toString()), method)
        .compose(call -> call.send(request))
        .compose(this::answer))
        .await(TIMEOUT);
  }

  protected <Req, Resp> GrpcClientRequest<Req, Resp> callPaused(ServiceMethod<Resp, Req> method, Req request)
      throws TimeoutException {
    return onContext(() -> client.request(SocketAddress.domainSocketAddress(socket.toString()), method)
        .compose(call -> call.send(request).map(response -> {
          response.pause();
          return call;
        })))
        .await(TIMEOUT);
  }

  protected <Resp> Answer<Resp> resume(GrpcClientRequest<?, Resp> call) throws TimeoutException {
    return onContext(() -> call.response().compose(response -> {
      Future<Answer<Resp>> answer = answer(response);
      response.resume();
      return answer;
    })).await(TIMEOUT);
  }

  private <T> Future<T> onContext(Supplier<Future<T>> call) {
    Promise<T> result = Promise.promise();
    context.runOnContext(_ -> call.get().onComplete(result));
    return result.future();
  }

  private <Resp> Future<Answer<Resp>> answer(GrpcClientResponse<?, Resp> response) {
    Promise<Answer<Resp>> answer = Promise.promise();
    List<Resp> messages = new ArrayList<>();
    response.handler(messages::add);
    response.endHandler(_ -> answer.tryComplete(new Answer<>(response.status(), response.statusMessage(),
        messages)));
    response.exceptionHandler(_ -> answer.tryComplete(new Answer<>(response.status(), response.statusMessage(),
        messages)));
    return answer.future();
  }

  protected <Req, Resp> Resp callForMessage(ServiceMethod<Resp, Req> method, Req request) throws TimeoutException {
    Answer<Resp> answer = call(method, request);
    assertThat(answer.status()).as(answer.message()).isEqualTo(GrpcStatus.OK);
    return answer.messages().getFirst();
  }

  protected <Req, Resp> List<Resp> callUntil(ServiceMethod<Resp, Req> method, Req request, Predicate<Resp> condition)
      throws TimeoutException {
    Promise<List<Resp>> found = Promise.promise();
    List<Resp> messages = new ArrayList<>();
    context.runOnContext(_ -> client.request(SocketAddress.domainSocketAddress(socket.toString()), method)
        .compose(call -> call.send(request).onSuccess(response -> response.handler(message -> {
          messages.add(message);
          if (condition.test(message) && found.tryComplete(List.copyOf(messages))) {
            call.cancel();
          }
        })))
        .onFailure(found::tryFail));
    return found.future().await(TIMEOUT);
  }

  protected CommandLine commandLine(String... arguments) {
    TestCommand command = new TestCommand(arguments);
    return CommandLine.newBuilder().setProgram(command.program().toString()).addAllArguments(command.arguments())
        .setWorkingFolder(folder.toString()).build();
  }

  protected String service(String name, Path program, String... arguments) {
    return name + ":\n  program: '" + program.toString().replace("'", "''") + "'\n  arguments: [" + new TestCommand(
        arguments).arguments().stream().map(argument -> "'" + argument.replace("'", "''") + "'").collect(Collectors
            .joining(", "))
        + "]\n";
  }

  protected Process startProcess(String id, String... arguments) throws TimeoutException {
    return startProcess(id, RestartPolicy.RESTART_POLICY_NEVER, arguments);
  }

  protected Process startProcess(String id, RestartPolicy policy, String... arguments) throws TimeoutException {
    return callForMessage(ProcessServiceGrpcClient.StartProcess, StartProcessRequest.newBuilder().setId(id)
        .setCommandLine(commandLine(arguments)).setRestartPolicy(policy).build());
  }

  protected Process awaitEnd(String id) throws TimeoutException {
    return callForMessage(ProcessServiceGrpcClient.WaitProcess, WaitProcessRequest.newBuilder().setId(id).build());
  }

  protected Process awaitProcess(String id, Predicate<Process> condition) throws TimeoutException,
      InterruptedException {
    Instant deadline = Instant.now().plus(TIMEOUT);
    while (true) {
      Optional<Process> found = listProcesses().stream().filter(process -> process.getId().equals(id)).findFirst();
      if (found.filter(condition).isPresent()) {
        return found.get();
      }
      assertThat(Instant.now()).as("process '" + id + "' by " + deadline).isBefore(deadline);
      Thread.sleep(20);
    }
  }

  protected TestJournal writeProcess(Process process) throws IOException {
    Path processFolder = dataDirectory.resolve("processes").resolve(UUID.randomUUID().toString());
    Files.createDirectories(processFolder);
    Files.write(processFolder.resolve("process.pb"), process.toByteArray());
    return new TestJournal(processFolder);
  }

  protected void assertStatus(Answer<?> answer, GrpcStatus status, String message) {
    assertThat(answer.status()).isEqualTo(status);
    assertThat(answer.message()).isEqualTo(message);
  }

  protected List<Process> listProcesses() throws TimeoutException {
    return callForMessage(ProcessServiceGrpcClient.ListProcesses, ListProcessesRequest.getDefaultInstance())
        .getProcessesList();
  }

  protected List<LogEntry> awaitEntries(String id, int count) throws TimeoutException, InterruptedException {
    Instant deadline = Instant.now().plus(TIMEOUT);
    while (true) {
      Answer<TailLogsResponse> answer = call(ProcessServiceGrpcClient.TailLogs, TailLogsRequest.newBuilder().setId(id)
          .addStreams(LogStream.LOG_STREAM_STDOUT).setAfterSequence(0).build());
      List<LogEntry> entries = answer.messages().stream().map(TailLogsResponse::getEntry).toList();
      if (entries.size() >= count) {
        return entries;
      }
      assertThat(Instant.now()).as(count + " entries of '" + id + "' by " + deadline).isBefore(deadline);
      Thread.sleep(50);
    }
  }
}
