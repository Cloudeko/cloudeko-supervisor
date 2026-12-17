package dev.cloudeko.supervisor.tests;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import dev.cloudeko.supervisor.api.v1.LogEntry;
import dev.cloudeko.supervisor.api.v1.LogGap;
import dev.cloudeko.supervisor.api.v1.LogStream;
import dev.cloudeko.supervisor.api.v1.Process;
import dev.cloudeko.supervisor.api.v1.ProcessServiceGrpcClient;
import dev.cloudeko.supervisor.api.v1.ProcessState;
import dev.cloudeko.supervisor.api.v1.TailLogsRequest;
import dev.cloudeko.supervisor.api.v1.TailLogsResponse;
import dev.cloudeko.supervisor.logging.impl.JournalRecord;
import io.vertx.grpc.client.GrpcClientRequest;
import io.vertx.grpc.common.GrpcStatus;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeoutException;
import java.util.stream.LongStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

class TailLogsTest extends SupervisorTest {

  private static final Process EXITED = Process.newBuilder().setId("web-1/main").setState(
      ProcessState.PROCESS_STATE_EXITED).setExitCode(0).build();
  private static final LogStream STDOUT = LogStream.LOG_STREAM_STDOUT;
  private static final LogStream STDERR = LogStream.LOG_STREAM_STDERR;

  @Nested
  class LastLines {

    @Test
    void sendsTheLastLinesOfAStream() throws TimeoutException {
      start();
      startProcess("web-1/main", "count", "5");
      awaitEnd("web-1/main");

      Answer<TailLogsResponse> answer = call(ProcessServiceGrpcClient.TailLogs, request(STDOUT).setLastLines(2)
          .build());

      assertThat(answer.status()).as(answer.message()).isEqualTo(GrpcStatus.OK);
      assertThat(texts(answer)).containsExactly("line 4", "line 5");
      assertThat(sequences(answer)).containsExactly(4L, 5L);
    }

    @Test
    void sendsTheLastLinesOfBothStreamsInTheOrderTheyCame() throws TimeoutException, IOException {
      writeFourEntries();
      start();

      Answer<TailLogsResponse> answer = call(ProcessServiceGrpcClient.TailLogs, request(STDOUT, STDERR)
          .setLastLines(3).build());

      assertThat(texts(answer)).containsExactly("b", "c", "d");
    }

    @Test
    void countsOnlyTheEntriesOfTheStreamsItNames() throws TimeoutException, IOException {
      writeFourEntries();
      start();

      Answer<TailLogsResponse> answer = call(ProcessServiceGrpcClient.TailLogs, request(STDOUT).setLastLines(2)
          .build());

      assertThat(texts(answer)).containsExactly("a", "c");
      assertThat(gaps(answer)).isEmpty();
    }

    @Test
    void sendsTheLastLinesAcrossFiles() throws TimeoutException, IOException {
      TestJournal journal = writeProcess(EXITED);
      journal.write(1, journal.entry(1, STDOUT, "a"), journal.entry(2, STDOUT, "b"));
      journal.write(3, journal.entry(3, STDOUT, "c"));
      start();

      Answer<TailLogsResponse> answer = call(ProcessServiceGrpcClient.TailLogs, request(STDOUT).setLastLines(2)
          .build());

      assertThat(texts(answer)).containsExactly("b", "c");
    }

    @Test
    void sendsEveryEntryWhenItHasFewer() throws TimeoutException, IOException {
      writeFourEntries();
      start();

      Answer<TailLogsResponse> answer = call(ProcessServiceGrpcClient.TailLogs, request(STDOUT, STDERR)
          .setLastLines(10).build());

      assertThat(texts(answer)).containsExactly("a", "b", "c", "d");
    }

    @Test
    void sendsNothingKeptForNoLastLines() throws TimeoutException, IOException {
      writeFourEntries();
      start();

      Answer<TailLogsResponse> answer = call(ProcessServiceGrpcClient.TailLogs, request(STDOUT).setLastLines(0)
          .build());

      assertThat(answer.status()).as(answer.message()).isEqualTo(GrpcStatus.OK);
      assertThat(answer.messages()).isEmpty();
    }

    @Test
    void followsOnlyWhatComesAfterNoLastLines() throws TimeoutException {
      start();
      startProcess("web-1/main", "count-slowly", "20");
      callUntil(ProcessServiceGrpcClient.TailLogs, request(STDOUT).setAfterSequence(0).setFollow(true).build(),
          _ -> true);

      Answer<TailLogsResponse> answer = call(ProcessServiceGrpcClient.TailLogs, request(STDOUT).setLastLines(0)
          .setFollow(true).build());

      assertThat(answer.status()).as(answer.message()).isEqualTo(GrpcStatus.OK);
      assertThat(sequences(answer)).isNotEmpty().doesNotContain(1L);
      assertThat(sequences(answer).getLast()).isEqualTo(20L);
    }

    @Test
    void sendsNothingOfAProcessWithoutAJournal() throws TimeoutException, IOException {
      writeProcess(EXITED);
      start();

      Answer<TailLogsResponse> answer = call(ProcessServiceGrpcClient.TailLogs, request(STDOUT).setLastLines(5)
          .build());

      assertThat(answer.status()).as(answer.message()).isEqualTo(GrpcStatus.OK);
      assertThat(answer.messages()).isEmpty();
    }
  }

  @Nested
  class AfterSequence {

    @Test
    void sendsAllThatIsKeptAfterZero() throws TimeoutException, IOException {
      writeFourEntries();
      start();

      Answer<TailLogsResponse> answer = call(ProcessServiceGrpcClient.TailLogs, request(STDOUT, STDERR)
          .setAfterSequence(0).build());

      assertThat(sequences(answer)).containsExactly(1L, 2L, 3L, 4L);
    }

    @Test
    void sendsTheEntriesAfterASequence() throws TimeoutException, IOException {
      writeFourEntries();
      start();

      Answer<TailLogsResponse> answer = call(ProcessServiceGrpcClient.TailLogs, request(STDOUT, STDERR)
          .setAfterSequence(2).build());

      assertThat(sequences(answer)).containsExactly(3L, 4L);
    }

    @Test
    void sendsNothingAfterTheLastSequence() throws TimeoutException, IOException {
      writeFourEntries();
      start();

      Answer<TailLogsResponse> answer = call(ProcessServiceGrpcClient.TailLogs, request(STDOUT, STDERR)
          .setAfterSequence(4).build());

      assertThat(answer.status()).as(answer.message()).isEqualTo(GrpcStatus.OK);
      assertThat(answer.messages()).isEmpty();
    }

    @Test
    void sendsTheEntriesOfAStreamItNamesAndSkipsTheOthersWithoutAGap() throws TimeoutException, IOException {
      writeFourEntries();
      start();

      Answer<TailLogsResponse> answer = call(ProcessServiceGrpcClient.TailLogs, request(STDERR).setAfterSequence(0)
          .build());

      assertThat(sequences(answer)).containsExactly(2L, 4L);
      assertThat(gaps(answer)).isEmpty();
    }

    @Test
    void sendsEachEntryWithItsStreamTimeAndPartialFlag() throws TimeoutException, IOException {
      TestJournal journal = writeProcess(EXITED);
      LogEntry entry = journal.entry(1, STDERR, "cut").toBuilder().setPartial(true).setDroppedLines(3).build();
      journal.write(1, entry);
      start();

      Answer<TailLogsResponse> answer = call(ProcessServiceGrpcClient.TailLogs, request(STDERR).setAfterSequence(0)
          .build());

      assertThat(answer.messages()).extracting(TailLogsResponse::getEntry).containsExactly(entry);
    }

    @Test
    void resumesABrokenTailAfterItsLastSequenceWithNoEntryTwice() throws TimeoutException {
      start();
      startProcess("web-1/main", "count-slowly", "10");
      List<TailLogsResponse> broken = callUntil(ProcessServiceGrpcClient.TailLogs, request(STDOUT).setAfterSequence(0)
          .setFollow(true).build(), response -> response.getEntry().getSequence() == 3);

      Answer<TailLogsResponse> resumed = call(ProcessServiceGrpcClient.TailLogs, request(STDOUT).setAfterSequence(3)
          .setFollow(true).build());

      List<Long> all = new ArrayList<>(broken.stream().map(response -> response.getEntry().getSequence()).toList());
      all.addAll(sequences(resumed));
      assertThat(all).containsExactlyElementsOf(LongStream.rangeClosed(1, 10).boxed().toList());
    }

    @Test
    void sendsAGapForTheEntriesThatWereDeleted() throws TimeoutException, IOException {
      TestJournal journal = writeProcess(EXITED);
      journal.write(101, journal.entry(101, STDOUT, "a"), journal.entry(102, STDOUT, "b"));
      start();

      Answer<TailLogsResponse> answer = call(ProcessServiceGrpcClient.TailLogs, request(STDOUT).setAfterSequence(50)
          .build());

      assertThat(answer.messages().getFirst().getGap()).isEqualTo(gap(51, 100));
      assertThat(sequences(answer)).containsExactly(101L, 102L);
    }

    @Test
    void sendsAGapForTheEntriesOfABrokenFile() throws TimeoutException, IOException {
      TestJournal journal = writeProcess(EXITED);
      journal.write(1, journal.entry(1, STDOUT, "a"), journal.entry(2, STDOUT, "b"));
      journal.append(1, new byte[] { 0, 0, 0, 9, 1, 2, 3, 4, 5 });
      journal.write(4, journal.entry(4, STDOUT, "d"));
      start();

      Answer<TailLogsResponse> answer = call(ProcessServiceGrpcClient.TailLogs, request(STDOUT).setAfterSequence(0)
          .build());

      assertThat(answer.messages()).extracting(response -> response.hasGap() ? "gap " + response.getGap()
          .getFirstSequence() + "-" + response.getGap().getLastSequence()
          : response.getEntry().getData()
              .toStringUtf8())
          .containsExactly("a", "b", "gap 3-3", "d");
    }

    @Test
    void endsAtAHalfWrittenRecordAtTheEndOfTheLastFile() throws TimeoutException, IOException {
      TestJournal journal = writeProcess(EXITED);
      journal.write(1, journal.entry(1, STDOUT, "a"), journal.entry(2, STDOUT, "b"));
      journal.append(1, Arrays.copyOf(JournalRecord.create(journal.entry(3, STDOUT, "c")).toBuffer().getBytes(), 10));
      start();

      Answer<TailLogsResponse> answer = call(ProcessServiceGrpcClient.TailLogs, request(STDOUT).setAfterSequence(0)
          .build());

      assertThat(answer.status()).as(answer.message()).isEqualTo(GrpcStatus.OK);
      assertThat(texts(answer)).containsExactly("a", "b");
      assertThat(gaps(answer)).isEmpty();
    }

    @Test
    void endsAFileAtARecordWithAWrongChecksum() throws TimeoutException, IOException {
      TestJournal journal = writeProcess(EXITED);
      journal.write(1, journal.entry(1, STDOUT, "a"));
      byte[] record = JournalRecord.create(journal.entry(2, STDOUT, "b")).toBuffer().getBytes();
      record[4] ^= 1;
      journal.append(1, record);
      journal.append(1, JournalRecord.create(journal.entry(3, STDOUT, "c")).toBuffer().getBytes());
      journal.write(4, journal.entry(4, STDOUT, "d"));
      start();

      Answer<TailLogsResponse> answer = call(ProcessServiceGrpcClient.TailLogs, request(STDOUT).setAfterSequence(0)
          .build());

      assertThat(texts(answer)).containsExactly("a", "d");
      assertThat(gaps(answer)).containsExactly(gap(2, 3));
    }

    @Test
    void endsAFileAtARecordLongerThanOneMiB() throws TimeoutException, IOException {
      TestJournal journal = writeProcess(EXITED);
      journal.write(1, journal.entry(1, STDOUT, "a"));
      journal.append(1, new byte[] { 0, 16, 0, 1, 0, 0, 0, 0 });
      journal.write(3, journal.entry(3, STDOUT, "c"));
      start();

      Answer<TailLogsResponse> answer = call(ProcessServiceGrpcClient.TailLogs, request(STDOUT).setAfterSequence(0)
          .build());

      assertThat(texts(answer)).containsExactly("a", "c");
      assertThat(gaps(answer)).containsExactly(gap(2, 2));
    }

    @Test
    void sendsAnEntryLargerThanOneRead() throws TimeoutException, IOException {
      TestJournal journal = writeProcess(EXITED);
      String large = "x".repeat(200 << 10);
      journal.write(1, journal.entry(1, STDOUT, "a"), journal.entry(2, STDOUT, large), journal.entry(3, STDOUT,
          "c"));
      start();

      Answer<TailLogsResponse> answer = call(ProcessServiceGrpcClient.TailLogs, request(STDOUT).setAfterSequence(0)
          .build());

      assertThat(answer.status()).as(answer.message()).isEqualTo(GrpcStatus.OK);
      assertThat(texts(answer)).containsExactly("a", large, "c");
    }

    @Test
    void sendsEveryEntryInOrderToAClientThatStopsReading() throws TimeoutException, IOException,
        InterruptedException {
      start();
      startProcess("web-1/main", "fill", "700");
      awaitEnd("web-1/main");
      awaitOpenJournalFiles(false);
      GrpcClientRequest<TailLogsRequest, TailLogsResponse> call = callPaused(ProcessServiceGrpcClient.TailLogs,
          request(STDOUT).setAfterSequence(0).build());
      awaitOpenJournalFiles(true);

      Answer<TailLogsResponse> answer = resume(call);

      assertThat(answer.status()).as(answer.message()).isEqualTo(GrpcStatus.OK);
      assertThat(gaps(answer)).isEmpty();
      assertThat(sequences(answer)).containsExactlyElementsOf(LongStream.rangeClosed(1, 700).boxed().toList());
      awaitOpenJournalFiles(false);
    }

    @Test
    void closesItsFileWhenTheClientCancels() throws TimeoutException, IOException, InterruptedException {
      start();
      startProcess("web-1/main", "fill", "700");
      awaitEnd("web-1/main");
      awaitOpenJournalFiles(false);
      GrpcClientRequest<TailLogsRequest, TailLogsResponse> call = callPaused(ProcessServiceGrpcClient.TailLogs,
          request(STDOUT).setAfterSequence(0).build());
      awaitOpenJournalFiles(true);

      call.cancel();

      awaitOpenJournalFiles(false);
    }

    @Test
    void sendsTheEntriesOfEveryRunInOneSequence() throws TimeoutException {
      start();
      startProcess("web-1/main", "count", "2");
      awaitEnd("web-1/main");
      startProcess("web-1/main", "count", "2");
      awaitEnd("web-1/main");

      Answer<TailLogsResponse> answer = call(ProcessServiceGrpcClient.TailLogs, request(STDOUT).setAfterSequence(0)
          .build());

      assertThat(sequences(answer)).containsExactly(1L, 2L, 3L, 4L);
      assertThat(texts(answer)).containsExactly("line 1", "line 2", "line 1", "line 2");
    }
  }

  @Nested
  class Follow {

    @Test
    void followsUntilTheProcessExits() throws TimeoutException {
      start();
      startProcess("web-1/main", "count-slowly", "5");

      Answer<TailLogsResponse> answer = call(ProcessServiceGrpcClient.TailLogs, request(STDOUT).setAfterSequence(0)
          .setFollow(true).build());

      assertThat(answer.status()).as(answer.message()).isEqualTo(GrpcStatus.OK);
      assertThat(texts(answer)).containsExactly("line 1", "line 2", "line 3", "line 4", "line 5");
    }

    @Test
    void endsAtTheEndOfWhatIsKeptForAProcessThatExited() throws TimeoutException, IOException {
      writeFourEntries();
      start();

      Answer<TailLogsResponse> answer = call(ProcessServiceGrpcClient.TailLogs, request(STDOUT, STDERR)
          .setAfterSequence(0).setFollow(true).build());

      assertThat(answer.status()).as(answer.message()).isEqualTo(GrpcStatus.OK);
      assertThat(sequences(answer)).containsExactly(1L, 2L, 3L, 4L);
    }

    @Test
    void followsAcrossFilesWithNoGap() throws TimeoutException, IOException {
      start();
      startProcess("web-1/main", "fill", "700");

      Answer<TailLogsResponse> answer = call(ProcessServiceGrpcClient.TailLogs, request(STDOUT).setAfterSequence(0)
          .setFollow(true).build());

      assertThat(answer.status()).as(answer.message()).isEqualTo(GrpcStatus.OK);
      assertThat(gaps(answer)).isEmpty();
      assertThat(sequences(answer)).containsExactlyElementsOf(LongStream.rangeClosed(1, 700).boxed().toList());
      try (Stream<Path> folders = Files.list(dataDirectory.resolve("processes"))) {
        assertThat(new TestJournal(folders.findFirst().orElseThrow()).listFiles()).hasSize(2);
      }
    }
  }

  @Nested
  class Refused {

    @Test
    void aSequencePastTheLastEntry() throws TimeoutException, IOException {
      writeFourEntries();
      start();

      Answer<TailLogsResponse> answer = call(ProcessServiceGrpcClient.TailLogs, request(STDOUT).setAfterSequence(5)
          .build());

      assertStatus(answer, GrpcStatus.OUT_OF_RANGE, "Sequence 5 is past the last entry, 4.");
    }

    @Test
    void aSequenceOfAProcessWithoutAJournal() throws TimeoutException, IOException {
      writeProcess(EXITED);
      start();

      Answer<TailLogsResponse> answer = call(ProcessServiceGrpcClient.TailLogs, request(STDOUT).setAfterSequence(1)
          .build());

      assertStatus(answer, GrpcStatus.OUT_OF_RANGE, "Sequence 1 is past the last entry, 0.");
    }

    @Test
    void negativeLastLines() throws TimeoutException, IOException {
      writeProcess(EXITED);
      start();

      Answer<TailLogsResponse> answer = call(ProcessServiceGrpcClient.TailLogs, request(STDOUT).setLastLines(-1)
          .build());

      assertStatus(answer, GrpcStatus.INVALID_ARGUMENT, "The request has -1 last lines.");
    }

    @Test
    void aNegativeSequence() throws TimeoutException, IOException {
      writeProcess(EXITED);
      start();

      Answer<TailLogsResponse> answer = call(ProcessServiceGrpcClient.TailLogs, request(STDOUT).setAfterSequence(-1)
          .build());

      assertStatus(answer, GrpcStatus.INVALID_ARGUMENT, "The request has sequence -1.");
    }

    @Test
    void aRequestWithoutAStart() throws TimeoutException, IOException {
      writeProcess(EXITED);
      start();

      Answer<TailLogsResponse> answer = call(ProcessServiceGrpcClient.TailLogs, request(STDOUT).build());

      assertStatus(answer, GrpcStatus.INVALID_ARGUMENT, "The request has no start.");
    }

    @Test
    void aRequestWithoutAStream() throws TimeoutException, IOException {
      writeProcess(EXITED);
      start();

      Answer<TailLogsResponse> answer = call(ProcessServiceGrpcClient.TailLogs, request().setAfterSequence(0)
          .build());

      assertStatus(answer, GrpcStatus.INVALID_ARGUMENT, "The request names no stream.");
    }

    @Test
    void anUnspecifiedStream() throws TimeoutException, IOException {
      writeProcess(EXITED);
      start();

      Answer<TailLogsResponse> answer = call(ProcessServiceGrpcClient.TailLogs, request(STDOUT,
          LogStream.LOG_STREAM_UNSPECIFIED).setAfterSequence(0).build());

      assertStatus(answer, GrpcStatus.INVALID_ARGUMENT, "The request names an unspecified stream.");
    }

    @Test
    void anIdThatNamesNoProcess() throws TimeoutException {
      start();

      Answer<TailLogsResponse> answer = call(ProcessServiceGrpcClient.TailLogs, request(STDOUT).setAfterSequence(0)
          .build());

      assertStatus(answer, GrpcStatus.NOT_FOUND, "Process 'web-1/main' does not exist.");
    }
  }

  private void awaitOpenJournalFiles(boolean isOpen) throws IOException, InterruptedException {
    assumeTrue(Files.isDirectory(Path.of("/proc/self/fd")));
    long deadline = System.nanoTime() + TIMEOUT.toNanos();
    while (countOpenJournalFiles() > 0 != isOpen) {
      assertThat(System.nanoTime()).as("journal files open: " + isOpen).isLessThan(deadline);
      Thread.sleep(10);
    }
  }

  private long countOpenJournalFiles() throws IOException {
    try (Stream<Path> fds = Files.list(Path.of("/proc/self/fd"))) {
      return fds.map(fd -> {
        try {
          return Files.readSymbolicLink(fd);
        } catch (IOException e) {
          return fd;
        }
      }).filter(target -> target.startsWith(dataDirectory) && target.getFileName().toString().startsWith(
          "journal.")).count();
    }
  }

  private void writeFourEntries() throws IOException {
    TestJournal journal = writeProcess(EXITED);
    journal.write(1, journal.entry(1, STDOUT, "a"), journal.entry(2, STDERR, "b"), journal.entry(3, STDOUT, "c"),
        journal.entry(4, STDERR, "d"));
  }

  private TailLogsRequest.Builder request(LogStream... streams) {
    return TailLogsRequest.newBuilder().setId("web-1/main").addAllStreams(List.of(streams));
  }

  private LogGap gap(long first, long last) {
    return LogGap.newBuilder().setFirstSequence(first).setLastSequence(last).build();
  }

  private List<String> texts(Answer<TailLogsResponse> answer) {
    return answer.messages().stream().filter(TailLogsResponse::hasEntry).map(response -> response.getEntry()
        .getData().toStringUtf8().strip()).toList();
  }

  private List<Long> sequences(Answer<TailLogsResponse> answer) {
    return answer.messages().stream().filter(TailLogsResponse::hasEntry).map(response -> response.getEntry()
        .getSequence()).toList();
  }

  private List<LogGap> gaps(Answer<TailLogsResponse> answer) {
    return answer.messages().stream().filter(TailLogsResponse::hasGap).map(TailLogsResponse::getGap).toList();
  }
}
