package dev.cloudeko.supervisor.logging.impl;

import dev.cloudeko.supervisor.api.v1.LogEntry;
import dev.cloudeko.supervisor.api.v1.LogStream;
import dev.cloudeko.supervisor.api.v1.TailLogsRequest;
import dev.cloudeko.supervisor.api.v1.TailLogsResponse;
import dev.cloudeko.supervisor.logging.internal.Journal;
import dev.cloudeko.supervisor.logging.internal.LogSink;
import io.vertx.core.Future;
import io.vertx.core.Vertx;
import io.vertx.core.streams.ReadStream;
import io.vertx.grpc.common.GrpcStatus;
import io.vertx.grpc.server.StatusException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * A {@link Journal} in the folder of a process, with the size of its segments and how many it keeps.
 */
public final class JournalImpl implements Journal {

  /**
   * The size past which the writer starts the next segment: 10 MiB.
   */
  public static final long MAX_SEGMENT_SIZE = 10L << 20;

  /**
   * How many segments the journal keeps, the one written included: 10.
   */
  public static final int MAX_SEGMENTS = 10;

  private static final Pattern FILE_NAME = Pattern.compile("journal\\.(\\d+)");

  private final Vertx vertx;
  private final Path folder;
  private final long maxSegmentSize;
  private final int maxSegments;

  public JournalImpl(Vertx vertx, Path folder, long maxSegmentSize, int maxSegments) {
    this.vertx = Objects.requireNonNull(vertx, "vertx");
    this.folder = Objects.requireNonNull(folder, "folder");
    this.maxSegmentSize = maxSegmentSize;
    this.maxSegments = maxSegments;
  }

  @Override
  public Future<LogSink> open() {
    return vertx.fileSystem().mkdirs(folder.toString())
        .compose(_ -> new JournalWriter(vertx, this, maxSegmentSize, maxSegments).open());
  }

  @Override
  public Future<ReadStream<TailLogsResponse>> tail(TailLogsRequest request, Future<?> ended) {
    Set<LogStream> streams = Set.copyOf(request.getStreamsList());
    if (streams.isEmpty() || !Set.of(LogStream.LOG_STREAM_STDOUT, LogStream.LOG_STREAM_STDERR).containsAll(streams)) {
      return Future.failedFuture(new IllegalArgumentException(streams.isEmpty() ? "The request names no stream."
          : "The request names an unspecified stream."));
    }
    return vertx.executeBlocking(() -> {
      long last = findLastSequence();
      long first = switch (request.getStartCase()) {
        case LAST_LINES -> findLastLines(request.getLastLines(), streams, last);
        case AFTER_SEQUENCE -> {
          if (request.getAfterSequence() < 0) {
            throw new IllegalArgumentException("The request has sequence " + request.getAfterSequence() + ".");
          }
          if (request.getAfterSequence() > last) {
            throw new StatusException(GrpcStatus.OUT_OF_RANGE, "Sequence " + request.getAfterSequence()
                + " is past the last entry, " + last + ".");
          }
          yield request.getAfterSequence() + 1;
        }
        case START_NOT_SET -> throw new IllegalArgumentException("The request has no start.");
      };
      return new JournalStream(vertx, this, streams, first, request.getFollow() ? Long.MAX_VALUE : last, request
          .getFollow() ? ended : Future.succeededFuture());
    }).compose(JournalStream::start);
  }

  /**
   * Opens a stream of a segment from a position, or of the segment that holds a sequence from its start, when the
   * segment is none or its file was deleted.
   *
   * @return the stream, or none when the journal has no segment
   */
  Future<Optional<JournalSegmentStream>> openStream(JournalSegment segment, long position, long sequence) {
    if (segment == null) {
      return vertx.executeBlocking(() -> findSegment(sequence)).compose(found -> found.isEmpty()
          ? Future.succeededFuture(Optional.empty())
          : openStream(found.get(), 0, sequence));
    }
    return segment.openStream(vertx, position).map(Optional::of).recover(failure -> failure
        .getCause() instanceof NoSuchFileException ? openStream(null, 0, sequence) : Future.failedFuture(failure));
  }

  /**
   * @return the segments of the journal, oldest first, and none when its folder is missing. It blocks.
   */
  List<JournalSegment> listSegments() throws IOException {
    try (Stream<Path> files = Files.list(folder)) {
      return files.map(file -> FILE_NAME.matcher(file.getFileName().toString()))
          .filter(Matcher::matches)
          .map(matcher -> getSegment(Long.parseLong(matcher.group(1))))
          .sorted(Comparator.comparingLong(JournalSegment::firstSequence))
          .toList();
    } catch (NoSuchFileException e) {
      return List.of();
    }
  }

  /**
   * @return the sequence of the last entry, the one before the first of the last segment when it is empty, and 0
   * without segments. It blocks.
   */
  long findLastSequence() throws IOException {
    List<JournalSegment> segments = listSegments();
    if (segments.isEmpty()) {
      return 0;
    }
    List<LogEntry> last = segments.getLast().readLast().entries();
    return last.isEmpty() ? segments.getLast().firstSequence() - 1 : last.getFirst().getSequence();
  }

  /**
   * @param count how many entries
   * @param streams the streams whose entries count
   * @param last the sequence of the last entry
   * @return the sequence of the first of the last entries of the streams, the oldest one kept when it has fewer, and
   * the one after the last when it has none or the count is 0. It blocks.
   * @throws IllegalArgumentException when the count is negative
   */
  long findLastLines(long count, Set<LogStream> streams, long last) throws IOException {
    if (count < 0) {
      throw new IllegalArgumentException("The request has " + count + " last lines.");
    }
    List<Long> found = new ArrayList<>();
    List<JournalSegment> segments = listSegments();
    for (int i = segments.size() - 1; i >= 0 && found.size() < count; i--) {
      found.addAll(0, segments.get(i).read(0, Long.MAX_VALUE).entries().stream().filter(entry -> streams.contains(entry
          .getStream())).map(LogEntry::getSequence).toList());
    }
    if (count == 0 || found.isEmpty()) {
      return last + 1;
    }
    return found.get((int) Math.max(0, found.size() - count));
  }

  /**
   * @param sequence a sequence
   * @return the segment that holds the sequence when it is kept, the oldest segment when it is not, and none without
   * segments. It blocks.
   */
  Optional<JournalSegment> findSegment(long sequence) throws IOException {
    List<JournalSegment> segments = listSegments();
    return segments.stream().filter(segment -> segment.firstSequence() <= sequence).reduce((_, later) -> later).or(
        () -> segments.stream().findFirst());
  }

  /**
   * @param segment a segment of the journal
   * @return the segment after it, or none. It blocks.
   */
  Optional<JournalSegment> findSegmentAfter(JournalSegment segment) throws IOException {
    return listSegments().stream().filter(later -> later.firstSequence() > segment.firstSequence()).findFirst();
  }

  /**
   * @param firstSequence the sequence of its first entry
   * @return the segment that starts at that sequence
   */
  JournalSegment getSegment(long firstSequence) {
    return new JournalSegment(folder.resolve("journal." + firstSequence), firstSequence);
  }

  /**
   * @return the address on the event bus where the writer publishes the sequence of its last entry after each write
   */
  String address() {
    return "cloudeko.supervisor.journal." + folder;
  }
}
