package dev.cloudeko.supervisor.tests;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assumptions.assumeThat;

import dev.cloudeko.supervisor.api.v1.LogEntry;
import dev.cloudeko.supervisor.api.v1.LogStream;
import dev.cloudeko.supervisor.logging.impl.JournalImpl;
import dev.cloudeko.supervisor.logging.impl.JournalRead;
import dev.cloudeko.supervisor.logging.impl.JournalRecord;
import dev.cloudeko.supervisor.logging.internal.Journal;
import dev.cloudeko.supervisor.logging.internal.LogSink;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeoutException;
import java.util.zip.CRC32C;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

class JournalTest extends VertxTest {

  private static final LogStream STDOUT = LogStream.LOG_STREAM_STDOUT;
  private static final LogStream STDERR = LogStream.LOG_STREAM_STDERR;

  @TempDir
  Path folder;

  private TestJournal journal;

  @BeforeEach
  void createJournal() {
    journal = new TestJournal(folder.resolve("process"));
  }

  @Nested
  class Write {

    @Test
    void numbersEachEntryFromOneAcrossBothStreams() throws TimeoutException, IOException {
      LogSink writer = open();

      writer.write(List.of(journal.line(STDOUT, "a"), journal.line(STDERR, "b"))).await(TIMEOUT);
      writer.write(List.of(journal.line(STDOUT, "c"))).await(TIMEOUT);
      writer.end().await(TIMEOUT);

      assertThat(journal.read()).containsExactly(journal.entry(1, STDOUT, "a"), journal.entry(2, STDERR, "b"), journal
          .entry(3, STDOUT, "c"));
    }

    @Test
    void keepsThePartialFlagOfAnEntry() throws TimeoutException, IOException {
      LogSink writer = open();

      writer.write(List.of(journal.line(STDOUT, "cut").toBuilder().setPartial(true).build())).await(TIMEOUT);
      writer.end().await(TIMEOUT);

      assertThat(journal.read()).singleElement().extracting(LogEntry::getPartial).isEqualTo(true);
    }

    @Test
    void keepsAnEmptyLine() throws TimeoutException, IOException {
      LogSink writer = open();

      writer.write(List.of(journal.line(STDOUT, ""))).await(TIMEOUT);
      writer.end().await(TIMEOUT);

      assertThat(journal.read()).containsExactly(journal.entry(1, STDOUT, ""));
    }

    @Test
    void goesOnFromTheSequenceAfterTheLastEntryWhenOpenedAgain() throws TimeoutException, IOException {
      write(open(), "a", "b");

      write(open(), "c");

      assertThat(journal.read()).extracting(LogEntry::getSequence).containsExactly(1L, 2L, 3L);
      assertThat(journal.listFiles()).containsExactly("journal.1");
    }

    @Test
    void writesEachRecordAsItsLengthItsChecksumAndItsEntry() throws TimeoutException, IOException {
      write(open(), "a");

      ByteBuffer record = ByteBuffer.wrap(Files.readAllBytes(journal.getSegment(1).path()));
      int length = record.getInt();
      int checksum = record.getInt();
      byte[] entry = Arrays.copyOfRange(record.array(), 8, record.limit());
      CRC32C crc = new CRC32C();
      crc.update(entry);

      assertThat(length).isEqualTo(entry.length);
      assertThat(checksum).isEqualTo((int) crc.getValue());
      assertThat(LogEntry.parseFrom(entry)).isEqualTo(journal.entry(1, STDOUT, "a"));
    }

    @Test
    void createsItsFolder() throws TimeoutException, IOException {
      journal = new TestJournal(folder.resolve("missing/process"));

      write(open(), "a");

      assertThat(journal.listFiles()).containsExactly("journal.1");
    }

    @Test
    void goesOnFromTheNameOfAnEmptyLastFile() throws TimeoutException, IOException {
      journal.write(7);

      write(open(), "a");

      assertThat(journal.read()).extracting(LogEntry::getSequence).containsExactly(7L);
    }

    @Test
    void leavesFilesThatAreNotItsOwn() throws TimeoutException, IOException {
      Files.createDirectories(journal.folder());
      Files.writeString(journal.folder().resolve("journal.next"), "other");
      Files.writeString(journal.folder().resolve("process.pb"), "other");

      write(open(), "a");

      assertThat(journal.folder().resolve("journal.next")).hasContent("other");
      assertThat(journal.read()).extracting(LogEntry::getSequence).containsExactly(1L);
    }

    @Test
    void failsToOpenWhenItsLastFileCannotBeRead() throws IOException {
      Files.createDirectories(journal.getSegment(1).path());

      assertThatThrownBy(() -> open()).hasMessageStartingWith("Journal file '" + journal.getSegment(1).path()
          + "' cannot be read: ");
    }
  }

  @Nested
  class Rotate {

    @Test
    void startsAFileNamedByItsFirstSequenceOnceTheNextWriteWouldPassTheMaxSize() throws TimeoutException,
        IOException {
      LogSink writer = open(2 * recordSize(), 10);

      for (String data : List.of("a", "b", "c", "d", "e")) {
        writer.write(List.of(journal.line(STDOUT, data))).await(TIMEOUT);
      }
      writer.end().await(TIMEOUT);

      assertThat(journal.listFiles()).containsExactly("journal.1", "journal.3", "journal.5");
      assertThat(journal.getSegment(3).read(0, Long.MAX_VALUE).entries()).extracting(LogEntry::getSequence)
          .containsExactly(3L, 4L);
    }

    @Test
    void writesTheEntriesOfOneWriteToOneFile() throws TimeoutException, IOException {
      LogSink writer = open(2 * recordSize(), 10);

      writer.write(List.of(journal.line(STDOUT, "a"))).await(TIMEOUT);
      writer.write(List.of(journal.line(STDOUT, "b"), journal.line(STDOUT, "c"), journal.line(STDOUT, "d"))).await(
          TIMEOUT);
      writer.end().await(TIMEOUT);

      assertThat(journal.listFiles()).containsExactly("journal.1", "journal.2");
      assertThat(journal.getSegment(2).read(0, Long.MAX_VALUE).entries()).hasSize(3);
    }

    @Test
    void keepsTheMaxNumberOfFilesAndDeletesTheOldest() throws TimeoutException, IOException {
      LogSink writer = open(recordSize(), 2);

      for (String data : List.of("a", "b", "c", "d")) {
        writer.write(List.of(journal.line(STDOUT, data))).await(TIMEOUT);
      }
      writer.end().await(TIMEOUT);

      assertThat(journal.listFiles()).containsExactly("journal.3", "journal.4");
    }

    @Test
    void goesOnFromTheLastFileWhenOpenedAgain() throws TimeoutException, IOException {
      LogSink writer = open(2 * recordSize(), 10);
      writer.write(List.of(journal.line(STDOUT, "a"), journal.line(STDOUT, "b"), journal.line(STDOUT, "c"))).await(
          TIMEOUT);
      writer.end().await(TIMEOUT);

      writer = open(2 * recordSize(), 10);
      writer.write(List.of(journal.line(STDOUT, "d"))).await(TIMEOUT);
      writer.end().await(TIMEOUT);

      assertThat(journal.listFiles()).containsExactly("journal.1", "journal.4");
    }
  }

  @Nested
  class Recover {

    @Test
    void cutsATornRecordAtTheEndOfItsLastFile() throws TimeoutException, IOException {
      write(open(), "a", "b");
      byte[] record = JournalRecord.create(journal.entry(3, STDOUT, "c")).toBuffer().getBytes();
      journal.append(1, Arrays.copyOf(record, 5));

      write(open(), "c");

      assertThat(journal.read()).containsExactly(journal.entry(1, STDOUT, "a"), journal.entry(2, STDOUT, "b"),
          journal.entry(3, STDOUT, "c"));
      assertThat(journal.getSegment(1).path()).hasSize(3L * recordSize());
    }

    @Test
    void cutsARecordWithAWrongChecksumAndWhatFollows() throws TimeoutException, IOException {
      write(open(), "a", "b", "c");
      byte[] bytes = Files.readAllBytes(journal.getSegment(1).path());
      bytes[recordSize() + 8] ^= 1;
      Files.write(journal.getSegment(1).path(), bytes);

      write(open(), "d");

      assertThat(journal.read()).containsExactly(journal.entry(1, STDOUT, "a"), journal.entry(2, STDOUT, "d"));
    }

    @Test
    void cutsARecordWithALengthPastTheMax() throws TimeoutException, IOException {
      write(open(), "a");
      journal.append(1, ByteBuffer.allocate(8).putInt(Integer.MAX_VALUE).putInt(0).array());

      write(open(), "b");

      assertThat(journal.read()).extracting(LogEntry::getSequence).containsExactly(1L, 2L);
    }

    @Test
    void cutsARecordWhoseEntryCannotBeParsed() throws TimeoutException, IOException {
      write(open(), "a");
      byte[] garbage = { (byte) 0xff, (byte) 0xff, (byte) 0xff };
      CRC32C crc = new CRC32C();
      crc.update(garbage);
      journal.append(1, ByteBuffer.allocate(8 + garbage.length).putInt(garbage.length).putInt((int) crc.getValue())
          .put(garbage).array());

      write(open(), "b");

      assertThat(journal.read()).extracting(LogEntry::getSequence).containsExactly(1L, 2L);
    }
  }

  @Nested
  class Read {

    @Test
    void readsNoFurtherRecordPastItsMaxBytes() throws TimeoutException, IOException {
      write(open(), "a", "b", "c");

      JournalRead first = journal.getSegment(1).read(0, 1);
      JournalRead rest = journal.getSegment(1).read(first.position(), Long.MAX_VALUE);

      assertThat(first.entries()).extracting(LogEntry::getSequence).containsExactly(1L);
      assertThat(first.position()).isEqualTo(recordSize());
      assertThat(rest.entries()).extracting(LogEntry::getSequence).containsExactly(2L, 3L);
      assertThat(rest.position()).isEqualTo(3L * recordSize());
    }

    @Test
    void readsNothingAtTheEndOfAFile() throws TimeoutException, IOException {
      write(open(), "a");

      JournalRead read = journal.getSegment(1).read(recordSize(), Long.MAX_VALUE);

      assertThat(read.entries()).isEmpty();
      assertThat(read.position()).isEqualTo(recordSize());
    }

    @Test
    void stopsAtARecordThatIsNotWhole() throws TimeoutException, IOException {
      write(open(), "a");
      journal.append(1, new byte[] { 0, 0 });

      JournalRead read = journal.getSegment(1).read(0, Long.MAX_VALUE);

      assertThat(read.entries()).hasSize(1);
      assertThat(read.position()).isEqualTo(recordSize());
    }
  }

  @Nested
  class Drop {

    @Test
    @DisabledOnOs(OS.WINDOWS)
    void dropsWhatItCannotWriteAndCountsItOnTheNextEntryOfItsStream() throws TimeoutException, IOException {
      LogSink writer = open(recordSize(), 10);
      writer.write(List.of(journal.line(STDOUT, "a"))).await(TIMEOUT);
      Files.setPosixFilePermissions(journal.folder(), PosixFilePermissions.fromString("r-xr-xr-x"));
      assumeThat(Files.isWritable(journal.folder())).as("not run as root").isFalse();

      try {
        writer.write(List.of(journal.line(STDOUT, "b"))).await(TIMEOUT);
        writer.write(List.of(journal.line(STDERR, "c"), journal.line(STDOUT, "d"))).await(TIMEOUT);
      } finally {
        Files.setPosixFilePermissions(journal.folder(), PosixFilePermissions.fromString("rwxr-xr-x"));
      }
      writer.write(List.of(journal.line(STDOUT, "e"))).await(TIMEOUT);
      writer.write(List.of(journal.line(STDERR, "f"))).await(TIMEOUT);
      writer.write(List.of(journal.line(STDOUT, "g"))).await(TIMEOUT);
      writer.end().await(TIMEOUT);

      assertThat(journal.read()).containsExactly(journal.entry(1, STDOUT, "a"), journal.entry(2, STDOUT, "e")
          .toBuilder().setDroppedLines(2).build(),
          journal.entry(3, STDERR, "f").toBuilder().setDroppedLines(1)
              .build(),
          journal.entry(4, STDOUT, "g"));
    }
  }

  private LogSink open() throws TimeoutException {
    return open(JournalImpl.MAX_SEGMENT_SIZE, JournalImpl.MAX_SEGMENTS);
  }

  private LogSink open(long maxSegmentSize, int maxSegments) throws TimeoutException {
    Journal opened = new JournalImpl(vertx, journal.folder(), maxSegmentSize, maxSegments);
    return opened.open().await(TIMEOUT);
  }

  private void write(LogSink writer, String... data) throws TimeoutException {
    writer.write(Arrays.stream(data).map(text -> journal.line(STDOUT, text)).toList()).await(TIMEOUT);
    writer.end().await(TIMEOUT);
  }

  private int recordSize() {
    return JournalRecord.create(journal.entry(1, STDOUT, "a")).toBuffer().length();
  }
}
