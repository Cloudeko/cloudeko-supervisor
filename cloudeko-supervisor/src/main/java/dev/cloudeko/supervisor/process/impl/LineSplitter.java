package dev.cloudeko.supervisor.process.impl;

import com.google.protobuf.ByteString;
import com.google.protobuf.Timestamp;
import dev.cloudeko.supervisor.api.v1.LogEntry;
import dev.cloudeko.supervisor.api.v1.LogStream;
import java.io.ByteArrayOutputStream;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * Splits one stream of a process into lines at each newline, each a {@link LogEntry} with its stream and the time it
 * was split, without the newline. A newline is {@code \n}, or {@code \r\n}, whatever the platform, as a program may
 * write either. A {@code \r} that no {@code \n} follows ends no line, as a program redraws a line with it, and stays
 * in the line. A line longer than 16 KiB is split into entries of 16 KiB, each partial, and so is the last line when
 * the stream ends without a newline.
 */
final class LineSplitter {

  private static final int MAX_LINE_LENGTH = 16 << 10;

  private final LogStream stream;
  private final ByteArrayOutputStream line = new ByteArrayOutputStream();
  private boolean isReturnHeld;

  LineSplitter(LogStream stream) {
    this.stream = stream;
  }

  /**
   * @param bytes the bytes the stream gave
   * @param length how many of them
   * @return the lines they end, none when they end none
   */
  List<LogEntry> split(byte[] bytes, int length) {
    List<LogEntry> entries = new ArrayList<>();
    for (int i = 0; i < length; i++) {
      if (bytes[i] == '\n') {
        isReturnHeld = false;
        entries.add(takeLine(false));
      } else {
        if (isReturnHeld) {
          append((byte) '\r', entries);
        }
        isReturnHeld = bytes[i] == '\r';
        if (!isReturnHeld) {
          append(bytes[i], entries);
        }
      }
    }
    return entries;
  }

  /**
   * @return the line the stream ended without a newline, in partial entries, or none
   */
  List<LogEntry> finish() {
    List<LogEntry> entries = new ArrayList<>();
    if (isReturnHeld) {
      isReturnHeld = false;
      append((byte) '\r', entries);
    }
    if (line.size() > 0) {
      entries.add(takeLine(true));
    }
    return entries;
  }

  private void append(byte character, List<LogEntry> entries) {
    if (line.size() == MAX_LINE_LENGTH) {
      entries.add(takeLine(true));
    }
    line.write(character);
  }

  private LogEntry takeLine(boolean isPartial) {
    Instant now = Instant.now();
    LogEntry entry = LogEntry.newBuilder().setStream(stream).setTime(Timestamp.newBuilder().setSeconds(now
        .getEpochSecond()).setNanos(now.getNano())).setData(ByteString.copyFrom(line.toByteArray())).setPartial(
            isPartial)
        .build();
    line.reset();
    return entry;
  }
}
