package dev.cloudeko.supervisor.logging.impl;

import dev.cloudeko.supervisor.api.v1.LogEntry;
import dev.cloudeko.supervisor.api.v1.LogGap;
import dev.cloudeko.supervisor.api.v1.LogStream;
import dev.cloudeko.supervisor.api.v1.TailLogsResponse;
import io.vertx.core.Context;
import io.vertx.core.Future;
import io.vertx.core.Handler;
import io.vertx.core.Vertx;
import io.vertx.core.eventbus.MessageConsumer;
import io.vertx.core.streams.ReadStream;
import java.util.Optional;
import java.util.Set;

/**
 * The entries of a {@link JournalImpl} of some streams, from a sequence to an end sequence, across its segments, with a
 * gap for each run of entries that are missing. At the end of what is kept, it waits for the next write until the
 * journal has ended. Setting its handler to {@code null} closes it.
 */
final class JournalStream implements ReadStream<TailLogsResponse> {

  private final Vertx vertx;
  private final JournalImpl journal;
  private final Set<LogStream> streams;
  private final long endSequence;
  private final Future<?> ended;
  private long nextSequence;
  private long lastWritten;
  private long demand = Long.MAX_VALUE;
  private JournalSegment segment;
  private long position;
  private JournalSegmentStream segmentStream;
  private MessageConsumer<Long> consumer;
  private boolean isWaiting;
  private boolean isClosed;
  private Handler<TailLogsResponse> handler;
  private Handler<Void> endHandler;
  private Handler<Throwable> exceptionHandler;

  JournalStream(Vertx vertx, JournalImpl journal, Set<LogStream> streams, long firstSequence, long endSequence,
      Future<?> ended) {
    this.vertx = vertx;
    this.journal = journal;
    this.streams = streams;
    this.nextSequence = firstSequence;
    this.endSequence = endSequence;
    this.ended = ended;
  }

  /**
   * @return the stream once it hears of each write of the journal
   */
  Future<ReadStream<TailLogsResponse>> start() {
    consumer = vertx.eventBus().localConsumer(journal.address(), message -> {
      lastWritten = message.body();
      wake();
    });
    Context context = vertx.getOrCreateContext();
    ended.onComplete(_ -> context.runOnContext(_ -> wake()));
    return consumer.completion().map(this);
  }

  @Override
  public JournalStream handler(Handler<TailLogsResponse> handler) {
    boolean isStarting = this.handler == null && handler != null;
    this.handler = handler;
    if (handler == null) {
      close();
    } else if (isStarting) {
      readSegment();
    }
    return this;
  }

  @Override
  public JournalStream endHandler(Handler<Void> endHandler) {
    this.endHandler = endHandler;
    return this;
  }

  @Override
  public JournalStream exceptionHandler(Handler<Throwable> handler) {
    this.exceptionHandler = handler;
    return this;
  }

  @Override
  public JournalStream pause() {
    demand = 0;
    if (segmentStream != null) {
      segmentStream.pause();
    }
    return this;
  }

  @Override
  public JournalStream fetch(long amount) {
    demand = demand + amount < 0 ? Long.MAX_VALUE : demand + amount;
    if (segmentStream != null) {
      segmentStream.fetch(amount);
    }
    return this;
  }

  @Override
  public JournalStream resume() {
    return fetch(Long.MAX_VALUE);
  }

  private void readSegment() {
    boolean isEnded = ended.isComplete();
    journal.openStream(segment, position, nextSequence).onSuccess(opened -> {
      if (isClosed) {
        opened.ifPresent(JournalSegmentStream::close);
      } else {
        startSegment(opened, isEnded);
      }
    }).onFailure(this::fail);
  }

  private void startSegment(Optional<JournalSegmentStream> opened, boolean isEnded) {
    if (opened.isEmpty()) {
      endOfJournal(isEnded);
      return;
    }
    segmentStream = opened.get();
    segment = segmentStream.segment();
    position = segmentStream.position();
    segmentStream.pause().handler(this::send).endHandler(_ -> endOfSegment(isEnded)).exceptionHandler(this::fail);
    if (demand > 0) {
      segmentStream.fetch(demand);
    }
  }

  private void send(LogEntry entry) {
    position = segmentStream.position();
    if (entry.getSequence() > endSequence) {
      end();
    } else if (entry.getSequence() >= nextSequence && handler != null) {
      if (entry.getSequence() > nextSequence) {
        handler.handle(TailLogsResponse.newBuilder().setGap(LogGap.newBuilder().setFirstSequence(nextSequence)
            .setLastSequence(entry.getSequence() - 1)).build());
      }
      nextSequence = entry.getSequence() + 1;
      if (streams.contains(entry.getStream())) {
        handler.handle(TailLogsResponse.newBuilder().setEntry(entry).build());
      }
    }
    if (demand != Long.MAX_VALUE && demand > 0) {
      demand--;
    }
  }

  private void endOfSegment(boolean isEnded) {
    segmentStream = null;
    JournalSegment current = segment;
    vertx.executeBlocking(() -> journal.findSegmentAfter(current)).onSuccess(next -> {
      if (next.isEmpty()) {
        endOfJournal(isEnded);
      } else if (!isClosed) {
        segment = next.get();
        position = 0;
        readSegment();
      }
    }).onFailure(this::fail);
  }

  private void endOfJournal(boolean isEnded) {
    if (isEnded || nextSequence > endSequence) {
      end();
    } else if (lastWritten >= nextSequence || ended.isComplete()) {
      readSegment();
    } else {
      isWaiting = true;
    }
  }

  private void wake() {
    if (isWaiting && !isClosed) {
      isWaiting = false;
      readSegment();
    }
  }

  private void end() {
    if (close() && endHandler != null) {
      endHandler.handle(null);
    }
  }

  private void fail(Throwable failure) {
    if (close() && exceptionHandler != null) {
      exceptionHandler.handle(failure);
    }
  }

  private boolean close() {
    if (isClosed) {
      return false;
    }
    isClosed = true;
    isWaiting = false;
    consumer.unregister();
    if (segmentStream != null) {
      segmentStream.close();
      segmentStream = null;
    }
    return true;
  }
}
