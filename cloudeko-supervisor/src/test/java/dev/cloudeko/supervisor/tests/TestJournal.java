package dev.cloudeko.supervisor.tests;

import com.google.protobuf.ByteString;
import com.google.protobuf.Timestamp;
import dev.cloudeko.supervisor.api.v1.LogEntry;
import dev.cloudeko.supervisor.api.v1.LogStream;
import dev.cloudeko.supervisor.logging.impl.JournalRecord;
import dev.cloudeko.supervisor.logging.impl.JournalSegment;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

record TestJournal(Path folder) {

  static final Timestamp TIME = Timestamp.newBuilder().setSeconds(1_700_000_000).build();

  LogEntry entry(long sequence, LogStream stream, String data) {
    return line(stream, data).toBuilder().setSequence(sequence).build();
  }

  LogEntry line(LogStream stream, String data) {
    return LogEntry.newBuilder().setStream(stream).setTime(TIME).setData(ByteString.copyFromUtf8(data)).build();
  }

  void write(long firstSequence, LogEntry... entries) throws IOException {
    Files.createDirectories(folder);
    append(firstSequence, new byte[0]);
    for (LogEntry entry : entries) {
      append(firstSequence, JournalRecord.create(entry).toBuffer().getBytes());
    }
  }

  void append(long firstSequence, byte[] bytes) throws IOException {
    Files.write(getSegment(firstSequence).path(), bytes, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
  }

  JournalSegment getSegment(long firstSequence) {
    return new JournalSegment(folder.resolve("journal." + firstSequence), firstSequence);
  }

  List<String> listFiles() throws IOException {
    return listSegments().stream().map(segment -> segment.path().getFileName().toString()).toList();
  }

  List<LogEntry> read() throws IOException {
    List<LogEntry> entries = new ArrayList<>();
    for (JournalSegment segment : listSegments()) {
      entries.addAll(segment.read(0, Long.MAX_VALUE).entries());
    }
    return entries;
  }

  private List<JournalSegment> listSegments() throws IOException {
    if (!Files.isDirectory(folder)) {
      return List.of();
    }
    try (Stream<Path> files = Files.list(folder)) {
      return files.filter(file -> file.getFileName().toString().matches("journal\\.\\d+"))
          .map(file -> getSegment(Long.parseLong(file.getFileName().toString().substring("journal.".length()))))
          .sorted(Comparator.comparingLong(JournalSegment::firstSequence))
          .toList();
    }
  }
}
