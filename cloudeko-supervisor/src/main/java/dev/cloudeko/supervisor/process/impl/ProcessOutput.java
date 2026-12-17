package dev.cloudeko.supervisor.process.impl;

import dev.cloudeko.supervisor.api.v1.LogEntry;
import dev.cloudeko.supervisor.api.v1.LogStream;
import dev.cloudeko.supervisor.logging.internal.LogSink;
import io.vertx.core.Context;
import io.vertx.core.Future;
import io.vertx.core.Promise;
import java.io.IOException;
import java.io.InputStream;
import java.util.List;

/**
 * The stdout and stderr of a program, which go to its sinks a line at a time, as a {@link LineSplitter} splits them.
 * A stream is read again only once the sinks wrote what was read of it.
 */
final class ProcessOutput {

  private static final System.Logger LOGGER = System.getLogger(ProcessOutput.class.getName());
  private static final int BUFFER_SIZE = 8192;

  private final Context context;
  private final List<LogSink> sinks;

  ProcessOutput(Context context, List<LogSink> sinks) {
    this.context = context;
    this.sinks = List.copyOf(sinks);
  }

  /**
   * Copies the stdout and stderr of a program to the sinks until both end, and then ends the sinks.
   *
   * @param program the program
   * @return done once the sinks ended
   */
  Future<Void> copy(Process program) {
    return Future.join(copy(program, program.getInputStream(), LogStream.LOG_STREAM_STDOUT), copy(program, program
        .getErrorStream(), LogStream.LOG_STREAM_STDERR))
        .transform(_ -> Future.join(sinks.stream().map(LogSink::end).toList()))
        .mapEmpty();
  }

  private Future<Void> copy(Process program, InputStream input, LogStream stream) {
    Promise<Void> copied = Promise.promise();
    Thread.ofVirtual().start(() -> {
      LineSplitter splitter = new LineSplitter(stream);
      byte[] buffer = new byte[BUFFER_SIZE];
      try (input) {
        for (int length = input.read(buffer); length >= 0; length = input.read(buffer)) {
          write(splitter.split(buffer, length));
        }
      } catch (IOException e) {
        LOGGER.log(System.Logger.Level.WARNING, () -> "The " + stream + " of process " + program.pid()
            + " cannot be read.", e);
      }
      splitter.finish().ifPresent(entry -> write(List.of(entry)));
      context.runOnContext(_ -> copied.complete());
    });
    return copied.future();
  }

  private void write(List<LogEntry> entries) {
    if (!entries.isEmpty()) {
      Promise<Void> written = Promise.promise();
      context.runOnContext(_ -> Future.join(sinks.stream().map(sink -> sink.write(entries)).toList()).onComplete(
          _ -> written.complete()));
      written.future().await();
    }
  }
}
