module dev.cloudeko.supervisor {

  requires dev.cloudeko.supervisor.api;
  requires io.vertx.grpc.common;
  requires io.vertx.grpc.server;
  requires jdk.unsupported;
  requires org.snakeyaml.engine;

  exports dev.cloudeko.supervisor;
  exports dev.cloudeko.supervisor.logging.impl to dev.cloudeko.supervisor.tests;
  exports dev.cloudeko.supervisor.logging.internal to dev.cloudeko.supervisor.tests;
  exports dev.cloudeko.supervisor.process.internal to dev.cloudeko.supervisor.tests;
}
