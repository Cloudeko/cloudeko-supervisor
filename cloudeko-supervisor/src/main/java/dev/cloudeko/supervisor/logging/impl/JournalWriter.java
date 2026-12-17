package dev.cloudeko.supervisor.logging.impl;

import dev.cloudeko.supervisor.api.v1.LogEntry;
import dev.cloudeko.supervisor.api.v1.LogStream;
import dev.cloudeko.supervisor.logging.internal.LogSink;
import io.vertx.core.Future;
import io.vertx.core.Vertx;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.eventbus.DeliveryOptions;
import io.vertx.core.file.AsyncFile;
import io.vertx.core.file.FileSystemException;
import io.vertx.core.file.OpenOptions;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The writer of a {@link JournalImpl}. It numbers each entry and sets its {@code dropped_lines}, appends the entries of
 * one write to the last segment, or to a new one when they would make the last larger than its maximum size, and
 * deletes the oldest segments past their maximum number. A write that fails drops its entries and is logged once until a write
 * succeeds again. The next write first cuts the file back to its last whole record.
 */
public final class JournalWriter implements LogSink {

  private static final System.Logger LOGGER = System.getLogger(JournalWriter.class.getName());

  private final Vertx vertx;
  private final JournalImpl journal;
  private final long maxSegmentSize;
  private final int maxSegments;
  private final Map<LogStream, Long> droppedByStream = new EnumMap<>(LogStream.class);
  private JournalSegment current;
  private AsyncFile file;
  private long size;
  private long nextSequence;
  private boolean isFailing;
  private Future<Void> lastWrite = Future.succeededFuture();

  JournalWriter(Vertx vertx, JournalImpl journal, long maxSegmentSize, int maxSegments) {
    this.vertx = vertx;
    this.journal = journal;
    this.maxSegmentSize = maxSegmentSize;
    this.maxSegments = maxSegments;
  }

  /**
   * Cuts the file of the last segment after its last whole record, and opens it.
   *
   * @return the writer, or a {@link FileSystemException} naming the last file when it cannot be read or cut
   */
  Future<LogSink> open() {
    return vertx.<Void> executeBlocking(() -> {
      List<JournalSegment> segments = journal.listSegments();
      current = segments.isEmpty() ? journal.getSegment(1) : segments.getLast();
      nextSequence = current.firstSequence();
      try {
        if (Files.exists(current.path())) {
          JournalRead last = current.readLast();
          nextSequence = last.entries().isEmpty() ? nextSequence : last.entries().getFirst().getSequence() + 1;
          size = last.position();
          cutAfterLastRecord();
        }
      } catch (IOException e) {
        throw new FileSystemException("Journal file '" + current.path() + "' cannot be read: " + e.getMessage(), e);
      }
      return null;
    }).compose(_ -> openFile()).map(this);
  }

  @Override
  public Future<Void> write(List<LogEntry> entries) {
    lastWrite = lastWrite.transform(_ -> append(entries));
    return lastWrite;
  }

  @Override
  public Future<Void> end() {
    lastWrite = lastWrite.transform(_ -> file == null ? Future.succeededFuture()
        : file.flush().transform(_ -> file.close()).otherwiseEmpty());
    return lastWrite;
  }

  private Future<Void> append(List<LogEntry> entries) {
    Buffer records = Buffer.buffer();
    Set<LogStream> streams = new HashSet<>();
    long sequence = nextSequence;
    for (LogEntry entry : entries) {
      records.appendBuffer(JournalRecord.create(entry.toBuilder().setSequence(sequence++).setDroppedLines(streams.add(
          entry.getStream()) ? droppedByStream.getOrDefault(entry.getStream(), 0L) : 0).build()).toBuffer());
    }
    long last = sequence - 1;
    return openFileWithRoom(records.length()).compose(_ -> file.write(records)).transform(written -> {
      if (written.succeeded()) {
        size += records.length();
        nextSequence = last + 1;
        droppedByStream.keySet().removeAll(streams);
        isFailing = false;
        vertx.eventBus().publish(journal.address(), last, new DeliveryOptions().setLocalOnly(true));
        return Future.succeededFuture();
      }
      entries.forEach(entry -> droppedByStream.merge(entry.getStream(), 1L, Long::sum));
      if (!isFailing) {
        LOGGER.log(System.Logger.Level.WARNING, () -> "Journal file '" + current.path() + "' cannot be written, so "
            + "its lines are dropped until it can be: " + written.cause().getMessage());
      }
      isFailing = true;
      Future<Void> closed = file == null ? Future.succeededFuture() : file.close().otherwiseEmpty();
      file = null;
      return closed;
    });
  }

  private Future<Void> openFileWithRoom(int length) {
    if (size > 0 && size + length > maxSegmentSize) {
      Future<Void> closed = file == null ? Future.succeededFuture() : file.close().otherwiseEmpty();
      file = null;
      return closed.compose(_ -> {
        current = journal.getSegment(nextSequence);
        size = 0;
        return openFile();
      }).compose(_ -> deleteOldSegments());
    }
    return file != null ? Future.succeededFuture() : vertx.<Void> executeBlocking(() -> {
      cutAfterLastRecord();
      return null;
    }).compose(_ -> openFile());
  }

  private void cutAfterLastRecord() throws IOException {
    if (Files.exists(current.path()) && Files.size(current.path()) > size) {
      LOGGER.log(System.Logger.Level.WARNING, () -> "Journal file '" + current.path() + "' is cut after its last whole "
          + "record, at byte " + size + ".");
      try (FileChannel channel = FileChannel.open(current.path(), StandardOpenOption.WRITE)) {
        channel.truncate(size);
      }
    }
  }

  private Future<Void> openFile() {
    return vertx.fileSystem().open(current.path().toString(), new OpenOptions().setWrite(true).setCreate(true)
        .setAppend(true)).onSuccess(opened -> file = opened).mapEmpty();
  }

  private Future<Void> deleteOldSegments() {
    return vertx.<Void> executeBlocking(() -> {
      List<JournalSegment> segments = new ArrayList<>(journal.listSegments());
      for (JournalSegment old : segments.subList(0, Math.max(0, segments.size() - maxSegments))) {
        Files.deleteIfExists(old.path());
      }
      return null;
    }).recover(failure -> {
      LOGGER.log(System.Logger.Level.WARNING, () -> "The oldest segments of journal '" + current.path().getParent()
          + "' cannot be deleted: " + failure.getMessage());
      return Future.succeededFuture();
    });
  }
}
