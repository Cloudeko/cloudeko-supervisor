package dev.cloudeko.supervisor.process.internal;

import dev.cloudeko.supervisor.api.v1.StartProcessRequest;
import io.vertx.core.Future;
import io.vertx.core.Vertx;
import io.vertx.core.file.FileSystemException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.snakeyaml.engine.v2.api.Load;
import org.snakeyaml.engine.v2.api.LoadSettings;
import org.snakeyaml.engine.v2.exceptions.MarkedYamlEngineException;
import org.snakeyaml.engine.v2.exceptions.YamlEngineException;
import org.snakeyaml.engine.v2.nodes.Tag;
import org.snakeyaml.engine.v2.schema.FailsafeSchema;

/**
 * The file {@code services.yaml}: a mapping of the name of each service to its program, its arguments and its
 * environment, in the order the services start.
 *
 * <pre>{@code
 * database:
 *   program: bin/database
 *   arguments: [data/database]
 * web:
 *   program: /usr/bin/web-server
 *   arguments: [--port, 8080]
 *   environment:
 *     LOG_LEVEL: debug
 * }</pre>
 *
 * <p>
 * {@code program} and {@code arguments} are required, and {@code environment} may be left out to add no variable. Every
 * value is text, so {@code 8080} is the text {@code "8080"}. A service runs in the folder of the file, and a relative
 * {@code program} is found from there. A message about the file never holds a value of it, as an argument or a
 * variable may hold a password.
 *
 * @param path the file
 */
public record ServicesFile(Path path) {

  /**
   * Reads the services.
   *
   * @param vertx the Vert.x instance
   * @return the request that starts the process of each service, whose ID is the name of the service, in the order of
   * the file. A failure is a {@link FileSystemException} when the file cannot be read, and an
   * {@link IllegalArgumentException} naming the file when it is empty, is not YAML, or a service lacks a field, has
   * one of the wrong type, or one it does not know.
   */
  public Future<List<StartProcessRequest>> read(Vertx vertx) {
    return vertx.fileSystem().readFile(path.toString())
        .recover(failure -> Future.failedFuture(new FileSystemException("Services file '" + path
            + "' cannot be read: " + failure.getMessage(), failure)))
        .compose(content -> {
          try {
            return Future.succeededFuture(parse(content.toString()));
          } catch (IllegalArgumentException e) {
            return Future.failedFuture(e);
          }
        });
  }

  private List<StartProcessRequest> parse(String content) {
    Object loaded;
    try {
      loaded = new Load(LoadSettings.builder().setSchema(new FailsafeSchema()).setTagConstructors(Map.of(Tag.NULL,
          _ -> null)).build()).loadFromString(content);
    } catch (MarkedYamlEngineException e) {
      throw new IllegalArgumentException("Services file '" + path + "' is not valid YAML: " + e.getProblem()
          + e.getProblemMark().map(mark -> ", at line " + (mark.getLine() + 1) + ", column " + (mark.getColumn() + 1))
              .orElse("")
          + ".", e);
    } catch (YamlEngineException e) {
      throw new IllegalArgumentException("Services file '" + path + "' is not valid YAML.", e);
    }
    if (loaded == null) {
      throw new IllegalArgumentException("Services file '" + path + "' is empty.");
    }
    if (!(loaded instanceof Map<?, ?> services)) {
      throw new IllegalArgumentException("Services file '" + path + "' is not a mapping of services.");
    }
    Path folder = path.toAbsolutePath().getParent();
    List<StartProcessRequest> requests = new ArrayList<>();
    services.forEach((name, fields) -> requests.add(new ServiceEntry(this, String.valueOf(name), fields).toRequest(
        folder)));
    return requests;
  }
}
