package dev.cloudeko.supervisor.process.internal;

import java.time.Instant;
import java.util.Objects;

/**
 * How the program of a {@link ProcessTree} exited.
 *
 * @param code the exit code of the program
 * @param time when the program exited
 */
public record ProcessExit(int code, Instant time) {

  public ProcessExit {
    Objects.requireNonNull(time, "time");
  }
}
