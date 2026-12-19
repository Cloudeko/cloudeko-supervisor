package dev.cloudeko.supervisor.process.impl;

import com.google.protobuf.InvalidProtocolBufferException;
import com.google.protobuf.Timestamp;
import dev.cloudeko.supervisor.api.v1.Process;
import dev.cloudeko.supervisor.api.v1.ProcessState;
import dev.cloudeko.supervisor.process.internal.ProcessExit;
import dev.cloudeko.supervisor.process.internal.ProcessTreeHandle;
import io.vertx.core.Future;
import io.vertx.core.Vertx;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.file.CopyOptions;
import io.vertx.core.file.FileSystemException;
import io.vertx.core.file.OpenOptions;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

/**
 * The folder of one process, {@code processes/<uuid>/}: its record, {@code process.pb}, and its journal. The folder is
 * named by a random UUID, never by the ID of the process, so no ID can name a path. It writes the record each time the
 * process runs, exits, or is lost.
 *
 * <p>
 * The record is written to {@code process.pb.next}, synced to disk, and moved over {@code process.pb} in one move, so
 * a crash leaves the old record or the new one, never a part.
 *
 * @param vertx the Vert.x instance
 * @param path the folder
 */
record ProcessFolder(Vertx vertx, Path path) {

  private static final System.Logger LOGGER = System.getLogger(ProcessFolder.class.getName());
  private static final String RECORD_FILE = "process.pb";

  /**
   * Reads the record when the supervisor starts. A record that says the process runs was written by a run of the
   * supervisor that stopped without stopping it: what still runs of it is stopped at once, and its record becomes
   * {@code LOST}. A folder without a record, which a start that the stop cut off leaves, is deleted.
   *
   * @return the record, none when the folder had none, or a failure naming the file when it cannot be read
   */
  Future<Optional<Process>> load() {
    String file = path.resolve(RECORD_FILE).toString();
    return vertx.fileSystem().exists(file).compose(exists -> exists
        ? vertx.fileSystem().readFile(file).compose(content -> parse(file, content)).compose(process -> process
            .getState() == ProcessState.PROCESS_STATE_RUNNING ? writeLost(process) : Future.succeededFuture(process))
            .map(Optional::of)
        : delete().map(Optional.empty()));
  }

  /**
   * Writes the record of a process whose program runs.
   *
   * @param id the ID of the process
   * @param handle what finds its program again
   * @param restarts how many times the process started again before this run
   * @return the record, {@code RUNNING}, once it is on disk
   */
  Future<Process> writeRunning(String id, ProcessTreeHandle handle, int restarts) {
    Process running = Process.newBuilder().setId(id).setState(ProcessState.PROCESS_STATE_RUNNING).setPid(handle.pid())
        .setStartedAt(toTimestamp(handle.startTime())).setRestarts(restarts).build();
    return write(running).map(running);
  }

  /**
   * Writes the record of a process that exited. A record that cannot be written is logged, and the process is kept
   * as exited all the same.
   *
   * @param running the record of the process while it ran
   * @param exit how it exited
   * @return the record, {@code EXITED}
   */
  Future<Process> writeExit(Process running, ProcessExit exit) {
    Process exited = running.toBuilder().setState(ProcessState.PROCESS_STATE_EXITED).setExitCode(exit.code())
        .setEndedAt(toTimestamp(exit.time())).build();
    return write(exited).otherwise(failure -> {
      LOGGER.log(System.Logger.Level.WARNING, () -> "The record of process '" + running.getId()
          + "' cannot be written: " + failure.getMessage());
      return null;
    }).map(exited);
  }

  Future<Void> delete() {
    return vertx.fileSystem().deleteRecursive(path.toString());
  }

  private Future<Process> parse(String file, Buffer content) {
    try {
      return content.length() == 0
          ? Future.failedFuture(new FileSystemException("Record '" + file + "' cannot be read: it is empty."))
          : Future.succeededFuture(Process.parseFrom(content.getBytes()));
    } catch (InvalidProtocolBufferException e) {
      return Future.failedFuture(new FileSystemException("Record '" + file + "' cannot be read: " + e.getMessage(),
          e));
    }
  }

  private Future<Process> writeLost(Process process) {
    ProcessTreeHandle handle = new ProcessTreeHandle(process.getPid(), Instant.ofEpochSecond(process.getStartedAt()
        .getSeconds(), process.getStartedAt().getNanos()));
    Process lost = process.toBuilder().setState(ProcessState.PROCESS_STATE_LOST).setEndedAt(toTimestamp(Instant
        .now())).build();
    return handle.stop(vertx, Duration.ZERO)
        .compose(_ -> write(lost))
        .onSuccess(_ -> LOGGER.log(System.Logger.Level.INFO, () -> "Process '" + process.getId()
            + "' ran when the supervisor stopped, and is lost."))
        .map(lost);
  }

  private Future<Void> write(Process process) {
    String next = path.resolve(RECORD_FILE + ".next").toString();
    return vertx.fileSystem().open(next, new OpenOptions().setWrite(true).setCreate(true).setTruncateExisting(true)
        .setDsync(true))
        .compose(file -> file.write(Buffer.buffer(process.toByteArray())).eventually(file::close))
        .compose(_ -> vertx.fileSystem().move(next, path.resolve(RECORD_FILE).toString(), new CopyOptions()
            .setAtomicMove(true).setReplaceExisting(true)));
  }

  private Timestamp toTimestamp(Instant time) {
    return Timestamp.newBuilder().setSeconds(time.getEpochSecond()).setNanos(time.getNano()).build();
  }
}
