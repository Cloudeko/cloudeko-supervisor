package dev.cloudeko.supervisor.logging.impl;

import dev.cloudeko.supervisor.api.v1.LogEntry;
import io.vertx.core.Future;
import io.vertx.core.Handler;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.file.AsyncFile;
import io.vertx.core.parsetools.RecordParser;
import io.vertx.core.streams.ReadStream;
import java.util.Optional;

/**
 * The entries of a {@link JournalSegment} from a position, as a stream. It ends at the end of its file, or at the first
 * record that is not whole or not valid, and closes the file when it ends.
 */
final class JournalSegmentStream implements ReadStream<LogEntry> {

  private final JournalSegment segment;
  private final AsyncFile file;
  private final RecordParser parser;
  private long position;
  private int length;
  private int checksum;
  private boolean isHeader = true;
  private boolean isValid = true;
  private Handler<LogEntry> handler;
  private Handler<Void> endHandler;

  JournalSegmentStream(JournalSegment segment, AsyncFile file, long position) {
    this.segment = segment;
    this.file = file;
    this.position = position;
    this.parser = RecordParser.newFixed(JournalRecord.HEADER_SIZE, file);
    parser.handler(this::handlePart).endHandler(_ -> close().onComplete(_ -> {
      if (endHandler != null) {
        endHandler.handle(null);
      }
    }));
  }

  /**
   * @return the segment it reads
   */
  JournalSegment segment() {
    return segment;
  }

  /**
   * @return the position after the last entry it sent
   */
  long position() {
    return position;
  }

  /**
   * Stops the stream before its end, and closes the file.
   *
   * @return done once the file is closed
   */
  Future<Void> close() {
    parser.handler(null);
    return file.close().otherwiseEmpty();
  }

  @Override
  public JournalSegmentStream handler(Handler<LogEntry> handler) {
    this.handler = handler;
    return this;
  }

  @Override
  public JournalSegmentStream endHandler(Handler<Void> endHandler) {
    this.endHandler = endHandler;
    return this;
  }

  @Override
  public JournalSegmentStream exceptionHandler(Handler<Throwable> handler) {
    parser.exceptionHandler(handler);
    return this;
  }

  @Override
  public JournalSegmentStream pause() {
    parser.pause();
    return this;
  }

  @Override
  public JournalSegmentStream resume() {
    parser.resume();
    return this;
  }

  @Override
  public JournalSegmentStream fetch(long amount) {
    parser.fetch(amount);
    return this;
  }

  private void handlePart(Buffer part) {
    if (!isValid) {
      return;
    }
    if (isHeader) {
      length = part.length() == JournalRecord.HEADER_SIZE ? part.getInt(0) : 0;
      checksum = part.length() == JournalRecord.HEADER_SIZE ? part.getInt(4) : 0;
      isValid = length > 0 && length <= JournalRecord.MAX_ENTRY_SIZE;
      isHeader = false;
      parser.fixedSizeMode(isValid ? length : JournalRecord.HEADER_SIZE);
      return;
    }
    Optional<LogEntry> entry = part.length() == length ? new JournalRecord(checksum, part).toEntry()
        : Optional.empty();
    isValid = entry.isPresent();
    isHeader = true;
    parser.fixedSizeMode(JournalRecord.HEADER_SIZE);
    if (isValid) {
      position += JournalRecord.HEADER_SIZE + length;
      handler.handle(entry.get());
    }
  }
}
