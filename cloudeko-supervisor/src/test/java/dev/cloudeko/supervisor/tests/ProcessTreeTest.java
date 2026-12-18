package dev.cloudeko.supervisor.tests;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import dev.cloudeko.supervisor.api.v1.CommandLine;
import dev.cloudeko.supervisor.api.v1.LogEntry;
import dev.cloudeko.supervisor.api.v1.LogStream;
import dev.cloudeko.supervisor.logging.internal.Journal;
import dev.cloudeko.supervisor.logging.internal.LogSink;
import dev.cloudeko.supervisor.process.internal.ProcessExit;
import dev.cloudeko.supervisor.process.internal.ProcessTree;
import dev.cloudeko.supervisor.process.internal.ProcessTreeHandle;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

class ProcessTreeTest extends VertxTest {

  private static final Duration STOP_TIMEOUT = Duration.ofSeconds(5);
  private static final int SIGTERM_EXIT_CODE = 143;
  private static final int SIGKILL_EXIT_CODE = 137;
  private static final int TERMINATED_EXIT_CODE = 1;

  @TempDir
  Path folder;

  private final List<ProcessTree> trees = new ArrayList<>();

  @AfterEach
  void stopTrees() throws TimeoutException {
    for (ProcessTree tree : trees) {
      tree.stop(Duration.ofMillis(1)).await(TIMEOUT);
    }
  }

  @Test
  void exitsWithTheExitCodeOfItsProgram() throws TimeoutException {
    ProcessTree tree = start(commandLine(Map.of(), "exit", "3"), List.of());

    assertThat(tree.exit().await(TIMEOUT).code()).isEqualTo(3);
  }

  @Test
  void reportsTheTimeOfItsExit() throws TimeoutException {
    Instant started = Instant.now();
    ProcessTree tree = start(commandLine(Map.of(), "exit", "0"), List.of());

    ProcessExit exit = tree.exit().await(TIMEOUT);

    assertThat(exit.time()).isBetween(started, Instant.now());
  }

  @Test
  void writesTheLinesOfStdoutAndStderrToItsSinks() throws TimeoutException, IOException {
    TestJournal journal = new TestJournal(folder.resolve("journal"));

    ProcessTree tree = start(commandLine(Map.of(), "print", "out\n", "err\n"), List.of(open(journal)));

    assertThat(tree.exit().await(TIMEOUT).code()).isZero();
    assertThat(journal.read()).extracting(LogEntry::getStream, entry -> entry.getData().toStringUtf8(),
        LogEntry::getPartial).containsExactlyInAnyOrder(tuple(LogStream.LOG_STREAM_STDOUT, "out", false),
            tuple(
                LogStream.LOG_STREAM_STDERR, "err", false));
  }

  @Test
  void writesToEverySink() throws TimeoutException, IOException {
    TestJournal journal = new TestJournal(folder.resolve("journal"));
    TestJournal copy = new TestJournal(folder.resolve("copy"));

    ProcessTree tree = start(commandLine(Map.of(), "print", "out\n", ""), List.of(open(journal), open(copy)));

    assertThat(tree.exit().await(TIMEOUT).code()).isZero();
    assertThat(texts(journal)).containsExactly("out");
    assertThat(texts(copy)).containsExactly("out");
  }

  @Test
  void cutsTheOutputIntoLinesAtEachNewline() throws TimeoutException, IOException {
    TestJournal journal = new TestJournal(folder.resolve("journal"));

    ProcessTree tree = start(commandLine(Map.of(), "print", "a\n\nb\r\n", ""), List.of(open(journal)));

    assertThat(tree.exit().await(TIMEOUT).code()).isZero();
    assertThat(journal.read()).extracting(entry -> entry.getData().toStringUtf8(), LogEntry::getPartial)
        .containsExactly(tuple("a", false), tuple("", false), tuple("b", false));
  }

  @Test
  void keepsACarriageReturnThatEndsNoLine() throws TimeoutException, IOException {
    TestJournal journal = new TestJournal(folder.resolve("journal"));

    ProcessTree tree = start(commandLine(Map.of(), "print", "10%\r50%\r\r\n", ""), List.of(open(journal)));

    assertThat(tree.exit().await(TIMEOUT).code()).isZero();
    assertThat(journal.read()).extracting(entry -> entry.getData().toStringUtf8(), LogEntry::getPartial)
        .containsExactly(tuple("10%\r50%\r", false));
  }

  @Test
  void keepsACarriageReturnThatEndsTheStream() throws TimeoutException, IOException {
    TestJournal journal = new TestJournal(folder.resolve("journal"));

    ProcessTree tree = start(commandLine(Map.of(), "print", "a\r", ""), List.of(open(journal)));

    assertThat(tree.exit().await(TIMEOUT).code()).isZero();
    assertThat(journal.read()).extracting(entry -> entry.getData().toStringUtf8(), LogEntry::getPartial)
        .containsExactly(tuple("a\r", true));
  }

  @Test
  void marksALastLineWithoutANewlinePartial() throws TimeoutException, IOException {
    TestJournal journal = new TestJournal(folder.resolve("journal"));

    ProcessTree tree = start(commandLine(Map.of(), "print", "a\nb", ""), List.of(open(journal)));

    assertThat(tree.exit().await(TIMEOUT).code()).isZero();
    assertThat(journal.read()).extracting(entry -> entry.getData().toStringUtf8(), LogEntry::getPartial)
        .containsExactly(tuple("a", false), tuple("b", true));
  }

  @Test
  void cutsALineLongerThan16KiBIntoPartialEntries() throws TimeoutException, IOException {
    TestJournal journal = new TestJournal(folder.resolve("journal"));

    ProcessTree tree = start(commandLine(Map.of(), "long-line", "40000", "\n"), List.of(open(journal)));

    assertThat(tree.exit().await(TIMEOUT).code()).isZero();
    assertThat(journal.read()).extracting(entry -> entry.getData().size(), LogEntry::getPartial).containsExactly(
        tuple(16_384, true), tuple(16_384, true), tuple(7_232, false));
  }

  @Test
  void keepsALineOfExactly16KiBWhole() throws TimeoutException, IOException {
    TestJournal journal = new TestJournal(folder.resolve("journal"));

    ProcessTree tree = start(commandLine(Map.of(), "long-line", "16384", "\n"), List.of(open(journal)));

    assertThat(tree.exit().await(TIMEOUT).code()).isZero();
    assertThat(journal.read()).extracting(entry -> entry.getData().size(), LogEntry::getPartial).containsExactly(
        tuple(16_384, false));
  }

  @Test
  void keepsALineOfExactly16KiBBeforeACarriageReturnAndNewlineWhole() throws TimeoutException, IOException {
    TestJournal journal = new TestJournal(folder.resolve("journal"));

    ProcessTree tree = start(commandLine(Map.of(), "long-line", "16384", "\r\n"), List.of(open(journal)));

    assertThat(tree.exit().await(TIMEOUT).code()).isZero();
    assertThat(journal.read()).extracting(entry -> entry.getData().size(), LogEntry::getPartial).containsExactly(
        tuple(16_384, false));
  }

  @Test
  void cutsALineOf16KiBAndACarriageReturnThatEndsNoLine() throws TimeoutException, IOException {
    TestJournal journal = new TestJournal(folder.resolve("journal"));

    ProcessTree tree = start(commandLine(Map.of(), "long-line", "16384", "\rx\n"), List.of(open(journal)));

    assertThat(tree.exit().await(TIMEOUT).code()).isZero();
    assertThat(journal.read()).extracting(entry -> entry.getData().toStringUtf8().length(), LogEntry::getPartial)
        .containsExactly(tuple(16_384, true), tuple(2, false));
  }

  @Test
  void timesEachLineWhenItIsRead() throws TimeoutException, IOException {
    TestJournal journal = new TestJournal(folder.resolve("journal"));
    Instant started = Instant.now();

    ProcessTree tree = start(commandLine(Map.of(), "print", "a\n", ""), List.of(open(journal)));

    assertThat(tree.exit().await(TIMEOUT).code()).isZero();
    LogEntry entry = journal.read().getFirst();
    assertThat(Instant.ofEpochSecond(entry.getTime().getSeconds(), entry.getTime().getNanos())).isBetween(started,
        Instant.now());
  }

  @Test
  void runsWithTheEnvironmentAndWorkingFolderOfItsCommandLine() throws TimeoutException, IOException {
    TestJournal journal = new TestJournal(folder.resolve("journal"));

    ProcessTree tree = start(commandLine(Map.of("WEATHER_UNITS", "metric"), "describe", "WEATHER_UNITS"), List.of(
        open(journal)));

    assertThat(tree.exit().await(TIMEOUT).code()).isZero();
    List<String> lines = texts(journal).stream().map(String::strip).toList();
    assertThat(lines).hasSize(2).first().isEqualTo("metric");
    assertThat(Files.isSameFile(Path.of(lines.getLast()), folder)).isTrue();
  }

  @Test
  void stopsEveryProcessOfTheTree() throws TimeoutException, IOException, InterruptedException {
    Path childPidFile = folder.resolve("child.pid");
    ProcessTree tree = start(commandLine(Map.of(), "start-child", childPidFile.toString()), List.of());
    long childPid = Long.parseLong(awaitFile(childPidFile));

    tree.stop(STOP_TIMEOUT).await(TIMEOUT);

    assertThat(ProcessHandle.of(childPid).filter(ProcessHandle::isAlive)).isEmpty();
  }

  @Test
  void findsItAgain() throws TimeoutException {
    ProcessTree tree = start(commandLine(Map.of(), "sleep"), List.of());

    ProcessTreeHandle handle = tree.handle();

    assertThat(handle.find()).map(ProcessHandle::pid).contains(handle.pid());
  }

  @Test
  void leavesAReusedPid() throws TimeoutException {
    ProcessTree tree = start(commandLine(Map.of(), "sleep"), List.of());
    ProcessTreeHandle reused = new ProcessTreeHandle(tree.handle().pid(), tree.handle().startTime()
        .minusSeconds(60));

    reused.stop(vertx, Duration.ZERO).await(TIMEOUT);

    assertThat(reused.find()).isEmpty();
    assertThat(tree.handle().find()).map(ProcessHandle::isAlive).contains(true);
  }

  @Test
  @DisabledOnOs(OS.WINDOWS)
  void stopsWithSigterm() throws TimeoutException, IOException, InterruptedException {
    TestJournal journal = new TestJournal(folder.resolve("journal"));
    ProcessTree tree = start(commandLine(Map.of(), "sleep"), List.of(open(journal)));
    awaitEntry(journal);
    Instant stopped = Instant.now();

    tree.stop(STOP_TIMEOUT).await(TIMEOUT);

    assertThat(tree.exit().await(TIMEOUT).code()).isEqualTo(SIGTERM_EXIT_CODE);
    assertThat(Duration.between(stopped, Instant.now())).isLessThan(STOP_TIMEOUT);
  }

  @Test
  @DisabledOnOs(OS.WINDOWS)
  void killsAProgramThatIgnoresSigtermAfterTheTimeout() throws TimeoutException, IOException,
      InterruptedException {
    TestJournal journal = new TestJournal(folder.resolve("journal"));
    ProcessTree tree = start(commandLine(Map.of(), "ignore-term"), List.of(open(journal)));
    awaitEntry(journal);
    Instant stopped = Instant.now();

    tree.stop(Duration.ofSeconds(1)).await(TIMEOUT);

    assertThat(tree.exit().await(TIMEOUT).code()).isEqualTo(SIGKILL_EXIT_CODE);
    assertThat(Duration.between(stopped, Instant.now())).isGreaterThanOrEqualTo(Duration.ofSeconds(1));
  }

  @Test
  @EnabledOnOs(OS.WINDOWS)
  void stopsAtOnceOnWindows() throws TimeoutException {
    ProcessTree tree = start(commandLine(Map.of(), "sleep"), List.of());
    Instant stopped = Instant.now();

    tree.stop(STOP_TIMEOUT).await(TIMEOUT);

    assertThat(tree.exit().await(TIMEOUT).code()).isEqualTo(TERMINATED_EXIT_CODE);
    assertThat(Duration.between(stopped, Instant.now())).isLessThan(STOP_TIMEOUT);
  }

  private ProcessTree start(CommandLine commandLine, List<LogSink> sinks) throws TimeoutException {
    ProcessTree tree = ProcessTree.create(vertx, commandLine, sinks).await(TIMEOUT);
    trees.add(tree);
    return tree;
  }

  private CommandLine commandLine(Map<String, String> environment, String... arguments) {
    TestCommand command = new TestCommand(arguments);
    return CommandLine.newBuilder().setProgram(command.program().toString()).addAllArguments(command.arguments())
        .putAllEnvironment(environment).setWorkingFolder(folder.toString()).build();
  }

  private String awaitFile(Path file) throws IOException, InterruptedException {
    Instant deadline = Instant.now().plus(TIMEOUT);
    while (!Files.exists(file) || Files.size(file) == 0) {
      assertThat(Instant.now()).as("file '" + file + "' by " + deadline).isBefore(deadline);
      Thread.sleep(10);
    }
    return Files.readString(file);
  }

  private void awaitEntry(TestJournal journal) throws IOException, InterruptedException {
    Instant deadline = Instant.now().plus(TIMEOUT);
    while (journal.read().isEmpty()) {
      assertThat(Instant.now()).as("an entry in '" + journal.folder() + "' by " + deadline).isBefore(deadline);
      Thread.sleep(10);
    }
  }

  private LogSink open(TestJournal journal) throws TimeoutException {
    return Journal.create(vertx, journal.folder()).open().await(TIMEOUT);
  }

  private List<String> texts(TestJournal journal) throws IOException {
    return journal.read().stream().map(entry -> entry.getData().toStringUtf8()).toList();
  }
}
