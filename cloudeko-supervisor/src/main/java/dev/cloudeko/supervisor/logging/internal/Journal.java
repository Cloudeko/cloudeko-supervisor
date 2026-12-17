package dev.cloudeko.supervisor.logging.internal;

import dev.cloudeko.supervisor.api.v1.TailLogsRequest;
import dev.cloudeko.supervisor.api.v1.TailLogsResponse;
import dev.cloudeko.supervisor.logging.impl.JournalImpl;
import io.vertx.core.Future;
import io.vertx.core.Vertx;
import io.vertx.core.streams.ReadStream;
import java.nio.file.Path;

/**
 * The journal of a process: an entry for each line of its stdout and stderr, in the order they came, across its runs.
 * Each entry has a sequence number, 1 for the first, then one more for each entry.
 *
 * <p>
 * The journal is segments in the folder of the process, each in the file {@code journal.<first sequence>}. A segment
 * is records of an entry: its length in 4 bytes, the CRC-32C of the entry in 4 bytes, and the entry. A record whose
 * length, checksum or entry is wrong ends what can be read of its segment. A segment is started once the next write
 * would make the current one larger than 10 MiB, and the journal keeps 10 segments and deletes the oldest.
 *
 * <p>
 * One writer at a time writes a journal, and any number of tails read it.
 */
public interface Journal {

  /**
   * @param vertx the Vert.x instance
   * @param folder the folder of the process
   * @return the journal of the process, whose segments need not exist yet
   */
  static Journal create(Vertx vertx, Path folder) {
    return new JournalImpl(vertx, folder, JournalImpl.MAX_SEGMENT_SIZE, JournalImpl.MAX_SEGMENTS);
  }

  /**
   * Opens the journal to write it. It cuts the last segment after its last whole record, which a crash may have left,
   * and goes on from the sequence after its last entry.
   *
   * @return the sink that writes the journal, or a failure when its last segment cannot be read or cut
   */
  Future<LogSink> open();

  /**
   * Finds where a {@code TailLogs} request starts, and streams the entries it asks for from there.
   *
   * @param request the request
   * @param ended done once nothing writes the journal anymore, where a stream that follows ends
   * @return the stream, or an {@link IllegalArgumentException} when the request is not valid, or {@code OUT_OF_RANGE}
   * when its sequence is past the last entry
   */
  Future<ReadStream<TailLogsResponse>> tail(TailLogsRequest request, Future<?> ended);
}
