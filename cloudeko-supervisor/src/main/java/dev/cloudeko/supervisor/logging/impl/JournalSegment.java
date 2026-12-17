package dev.cloudeko.supervisor.logging.impl;

import dev.cloudeko.supervisor.api.v1.LogEntry;
import io.vertx.core.Future;
import io.vertx.core.Vertx;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.file.OpenOptions;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * A segment of a {@link dev.cloudeko.supervisor.logging.internal.Journal}: the {@link JournalRecord records} of its
 * entries from a first sequence, in the file {@code journal.<first sequence>}.
 *
 * @param path the file of the segment
 * @param firstSequence the sequence of its first entry
 */
public record JournalSegment(Path path, long firstSequence) {

  private static final int READ_BUFFER_SIZE = 64 << 10;

  /**
   * Opens a stream of the entries of the segment from a position.
   *
   * @param vertx the Vert.x instance
   * @param position the position of the first record
   * @return the stream, or a failure when the file cannot be opened, such as when it was deleted
   */
  Future<JournalSegmentStream> openStream(Vertx vertx, long position) {
    return vertx.fileSystem().open(path.toString(), new OpenOptions().setRead(true).setWrite(false).setCreate(false))
        .map(file -> new JournalSegmentStream(this, file.setReadPos(position).setReadBufferSize(READ_BUFFER_SIZE), position));
  }

  /**
   * Reads the records from a position. It blocks.
   *
   * @param position the position of the first record
   * @param maxBytes the most bytes of records to read, past which it reads no further record
   * @return the entries, which end at the end of the file or at the first record that is not whole or not valid
   */
  public JournalRead read(long position, long maxBytes) throws IOException {
    List<LogEntry> entries = new ArrayList<>();
    long next = position;
    try (FileChannel channel = FileChannel.open(path)) {
      ByteBuffer header = ByteBuffer.allocate(JournalRecord.HEADER_SIZE);
      while (next - position < maxBytes && readFully(channel, header.clear(), next)) {
        int length = header.getInt(0);
        if (length <= 0 || length > JournalRecord.MAX_ENTRY_SIZE) {
          break;
        }
        ByteBuffer data = ByteBuffer.allocate(length);
        if (!readFully(channel, data, next + JournalRecord.HEADER_SIZE)) {
          break;
        }
        Optional<LogEntry> entry = new JournalRecord(header.getInt(4), Buffer.buffer(data.array())).toEntry();
        if (entry.isEmpty()) {
          break;
        }
        entries.add(entry.get());
        next += JournalRecord.HEADER_SIZE + length;
      }
    }
    return new JournalRead(entries, next);
  }

  /**
   * Reads the file to its end. It blocks.
   *
   * @return its last entry, none when it has none, and the position after its last whole record
   */
  public JournalRead readLast() throws IOException {
    JournalRead last = new JournalRead(List.of(), 0);
    for (JournalRead read = read(0, JournalRecord.MAX_ENTRY_SIZE); !read.entries().isEmpty(); read = read(read.position(),
        JournalRecord.MAX_ENTRY_SIZE)) {
      last = new JournalRead(List.of(read.entries().getLast()), read.position());
    }
    return last;
  }

  private boolean readFully(FileChannel channel, ByteBuffer buffer, long position) throws IOException {
    while (buffer.hasRemaining()) {
      if (channel.read(buffer, position + buffer.position()) < 0) {
        return false;
      }
    }
    return true;
  }
}
