package dev.cloudeko.supervisor.logging.internal;

import dev.cloudeko.supervisor.api.v1.LogEntry;
import dev.cloudeko.supervisor.api.v1.LogStream;
import io.vertx.core.Future;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * The lines of some streams of a process in the supervisor's log: a {@link System.Logger} named
 * {@code process.<id>.stdout} or {@code .stderr}, with a record for each entry, without a carriage return at its end.
 */
public final class SystemLoggerSink implements LogSink {

  private final Map<LogStream, System.Logger> loggerByStream;

  public SystemLoggerSink(String id, Set<LogStream> streams) {
    this.loggerByStream = streams.stream().collect(Collectors.toMap(stream -> stream,
        stream -> System
            .getLogger("process." + id + "." + (stream == LogStream.LOG_STREAM_STDOUT ? "stdout" : "stderr"))));
  }

  @Override
  public Future<Void> write(List<LogEntry> entries) {
    for (LogEntry entry : entries) {
      System.Logger logger = loggerByStream.get(entry.getStream());
      if (logger != null) {
        String text = entry.getData().toStringUtf8();
        logger.log(System.Logger.Level.INFO, text.endsWith("\r") ? text.substring(0, text.length() - 1) : text);
      }
    }
    return Future.succeededFuture();
  }

  @Override
  public Future<Void> end() {
    return Future.succeededFuture();
  }
}
