package dev.cloudeko.supervisor.logging.impl;

import com.google.protobuf.InvalidProtocolBufferException;
import dev.cloudeko.supervisor.api.v1.LogEntry;
import io.vertx.core.buffer.Buffer;
import java.util.Optional;
import java.util.zip.CRC32C;

/**
 * The record of an entry in a {@link JournalSegment}: the length of the entry in 4 bytes, the CRC-32C of the entry in
 * 4 bytes, and the entry. A record whose length is not from 1 byte to 1 MiB, whose checksum is wrong, or whose entry
 * cannot be parsed ends what can be read of its segment.
 *
 * @param checksum the CRC-32C of the entry
 * @param data the entry
 */
public record JournalRecord(int checksum, Buffer data) {

  static final int HEADER_SIZE = 8;
  static final int MAX_ENTRY_SIZE = 1 << 20;

  /**
   * @param entry an entry
   * @return the record of the entry
   */
  public static JournalRecord create(LogEntry entry) {
    byte[] bytes = entry.toByteArray();
    CRC32C checksum = new CRC32C();
    checksum.update(bytes);
    return new JournalRecord((int) checksum.getValue(), Buffer.buffer(bytes));
  }

  /**
   * @return the record as it is written
   */
  public Buffer toBuffer() {
    return Buffer.buffer(HEADER_SIZE + data.length()).appendInt(data.length()).appendInt(checksum).appendBuffer(data);
  }

  /**
   * @return the entry, or none when its checksum is wrong or it cannot be parsed
   */
  Optional<LogEntry> toEntry() {
    byte[] bytes = data.getBytes();
    CRC32C actual = new CRC32C();
    actual.update(bytes);
    try {
      return (int) actual.getValue() == checksum ? Optional.of(LogEntry.parseFrom(bytes)) : Optional.empty();
    } catch (InvalidProtocolBufferException e) {
      return Optional.empty();
    }
  }
}
