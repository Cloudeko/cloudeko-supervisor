# Call the supervisor from Java

A Java program calls the supervisor through `ProcessServiceGrpcClient`, a Vert.x gRPC client.

1. Import the Vert.x BOM `io.vertx:vertx-dependencies` 5.2.1 or later, which sets the version of
   `vertx-grpc-client`, and add the dependencies:

   <!-- x-release-please-released-start-version -->
   ```xml
   <dependency>
     <groupId>dev.cloudeko</groupId>
     <artifactId>cloudeko-supervisor-api</artifactId>
     <version>0.2.0</version>
   </dependency>
   <dependency>
     <groupId>io.vertx</groupId>
     <artifactId>vertx-grpc-client</artifactId>
   </dependency>
   ```
   <!-- x-release-please-released-end -->

2. In a named module, require both:

   ```java
   requires dev.cloudeko.supervisor.api;
   requires io.vertx.grpc.client;
   ```

3. Create the client on the socket of the supervisor, start a process, print its lines as it writes them, and read
   its exit code once it exited:

   ```java
   import dev.cloudeko.supervisor.api.v1.CommandLine;
   import dev.cloudeko.supervisor.api.v1.LogStream;
   import dev.cloudeko.supervisor.api.v1.ProcessServiceGrpcClient;
   import dev.cloudeko.supervisor.api.v1.RestartPolicy;
   import dev.cloudeko.supervisor.api.v1.StartProcessRequest;
   import dev.cloudeko.supervisor.api.v1.TailLogsRequest;
   import dev.cloudeko.supervisor.api.v1.WaitProcessRequest;
   import io.vertx.core.Promise;
   import io.vertx.core.Vertx;
   import io.vertx.core.net.SocketAddress;
   import io.vertx.grpc.client.GrpcClient;

   Vertx vertx = Vertx.vertx();
   ProcessServiceGrpcClient supervisor = ProcessServiceGrpcClient.create(GrpcClient.client(vertx),
       SocketAddress.domainSocketAddress("/var/lib/cloudeko/supervisor/supervisor.sock"));

   StartProcessRequest request = StartProcessRequest.newBuilder()
       .setId("backup/run")
       .setCommandLine(CommandLine.newBuilder()
           .setProgram("/usr/bin/rsync")
           .addArguments("-a")
           .addArguments("/srv/data/")
           .addArguments("/mnt/backup/")
           .setWorkingFolder("/srv"))
       .setRestartPolicy(RestartPolicy.RESTART_POLICY_NEVER)
       .build();

   supervisor.startProcess(request)
       .compose(started -> supervisor.tailLogs(TailLogsRequest.newBuilder()
           .setId(started.getId())
           .addStreams(LogStream.LOG_STREAM_STDOUT)
           .addStreams(LogStream.LOG_STREAM_STDERR)
           .setAfterSequence(0)
           .setFollow(true)
           .build()))
       .compose(events -> {
         Promise<Void> ended = Promise.promise();
         events.handler(event -> {
           if (event.hasEntry()) {
             System.out.println(event.getEntry().getData().toStringUtf8());
           }
         });
         events.endHandler(_ -> ended.complete());
         events.exceptionHandler(ended::fail);
         return ended.future();
       })
       .compose(_ -> supervisor.waitProcess(WaitProcessRequest.newBuilder().setId("backup/run").build()))
       .onSuccess(process -> System.out.println("Exit code " + process.getExitCode()));
   ```

   `after_sequence` 0 sends every entry that is kept, which for an ID that ran before has the lines of its earlier
   runs too. With `follow`, the tail ends once the process exited and every line is sent.

   `RESTART_POLICY_NEVER` runs the backup once. A program that must run without end, such as a server, sets
   `RESTART_POLICY_ALWAYS` or `RESTART_POLICY_ON_FAILURE`, and the supervisor starts it again when it exits. Then
   `WaitProcess` and a tail that follows end with each run, and `restarts` of the process counts the runs after the
   first.

4. Once the program no longer needs the process and its lines, remove it:

   ```java
   import dev.cloudeko.supervisor.api.v1.RemoveProcessRequest;

   supervisor.removeProcess(RemoveProcessRequest.newBuilder().setId("backup/run").build());
   ```

A call that fails with a gRPC status fails its future with `InvalidStatusException`. Its `actualStatus()` returns
the status, as [Process service](../reference/process-service.md#errors-of-a-call) lists them.
