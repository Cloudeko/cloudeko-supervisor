package dev.cloudeko.supervisor.logging.internal;

import dev.cloudeko.supervisor.api.v1.LogEntry;
import dev.cloudeko.supervisor.logging.impl.JournalWriter;
import io.vertx.core.Future;
import java.util.List;

/**
 * Where the lines of a process go, of both its streams, as entries with their stream, their time, their data and
 * whether they are partial. A sink never fails a write: what it cannot write, it drops, and says so where it can.
 */
public sealed interface LogSink permits JournalWriter, SystemLoggerSink {

  /**
   * @param entries the entries, in the order they came
   * @return done once the entries are written or dropped
   */
  Future<Void> write(List<LogEntry> entries);

  /**
   * @return done once every write is done and the sink is closed
   */
  Future<Void> end();
}
