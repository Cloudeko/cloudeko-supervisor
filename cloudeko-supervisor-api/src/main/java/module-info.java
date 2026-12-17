module dev.cloudeko.supervisor.api {

  requires transitive com.google.protobuf;
  requires transitive io.vertx.core;
  requires static io.vertx.grpc.client;
  requires static io.vertx.grpc.common;
  requires static io.vertx.grpc.server;
  requires static io.vertx.codegen.api;

  exports dev.cloudeko.supervisor.api.v1;
}
