# Services and processes

The supervisor runs processes. A process is a program and every process it starts, kept under an ID. The supervisor
starts it, keeps its output, reports its exit, and keeps all of it after it exited, across restarts of the
supervisor, until it is removed. There are two kinds of process, served by the same calls.

## Services

A service is a process that the [services file](../reference/services-file.md) names, and its ID is its name. The
supervisor starts every service when it starts, in the order of the file, and does not wait for one to be ready
before it starts the next. A service counts as started once its program runs.

When a service exits, or its program cannot start, the supervisor starts it again after a delay, as the restart policy
`RESTART_POLICY_ALWAYS` does for a process of a program. The delay is 1 s, and doubles at each start up to 1 min. A run of 1 min or longer sets it back to 1 s. The supervisor never gives up,
so a service whose program is missing is tried once a minute until the supervisor stops. It logs each exit with its
code, and each failed start with its reason. `restarts` of a service counts how many times it started again since the
supervisor started.

A program lists a service, waits for it and tails its logs as any process. It cannot start, stop or remove one:
`StartProcess` of its ID fails with `ALREADY_EXISTS`, and `StopProcess` and `RemoveProcess` fail with
`FAILED_PRECONDITION`, even before the service ever ran.

A process is a service while the services file names it. The supervisor reads the file once, when it starts. A
service removed from the file is not started at the next start of the supervisor, and becomes a process like any
other, which a program may remove.

## Processes of programs

A program starts a process with `StartProcess`, under an ID of its own choice, such as `web-1/main`. An ID is names
of 1 to 63 letters, digits, `.`, `_` and `-`, each starting with a letter or a digit, joined by `/`, at most 253 in
all.

A `StartProcess` under the ID of a process that exited is its next run, and its journal goes on. A start under the ID
of a process that runs fails with `ALREADY_EXISTS`.

### Restarts

The `restart_policy` of `StartProcess` says whether the supervisor starts the process again once its program exits.
It is required: a request without one fails with `INVALID_ARGUMENT`.

| Policy                      | When the supervisor starts the process again                    |
| --------------------------- | --------------------------------------------------------------- |
| `RESTART_POLICY_NEVER`      | Never. The process stays `EXITED`                               |
| `RESTART_POLICY_ALWAYS`     | Each time its program exits, whatever its exit code             |
| `RESTART_POLICY_ON_FAILURE` | Each time its program exits with a code other than 0            |

The supervisor waits before each start, as it does for a service: 1 s, doubled at each start up to 1 min, and set
back to 1 s after a run of 1 min or longer. Between two runs the process is `EXITED`, with the exit code of the run
that ended. A start again that fails, such as when the program is gone, is tried again after the next delay, without
end. The start that `StartProcess` asks for is never tried again: when it fails, the call fails.

`restarts` of a process counts how many times the supervisor started it again since `StartProcess` started it. A start
that failed does not count. Every run writes to the same journal, so a tail from the start sends the lines of every run.

`WaitProcess` returns at the end of a run, and a tail that follows ends there too. To wait for the next run, a program
waits until `restarts` grows, such as by listing the processes.

The restarts end when:

- `StopProcess` stops the process. It also cancels a start that waits for its delay, and stops a start that began.
- `RemoveProcess` removes the process.
- `StartProcess` starts the ID again, with its own policy, even when that start fails.
- The supervisor stops. It never stores the program of a process, so once it starts again it starts no process of a
  program again. The process stays as it was found.

`StopProcess` asks the program to stop with `SIGTERM` on Linux and macOS, and kills it and every process it started
once it exited or the timeout passed. Windows has no `SIGTERM`, so there the supervisor kills them at once.
`StopProcess` returns once every process of it exited. `RemoveProcess` forgets a process that does not run, and
deletes its output.

## States

| State     | What it means                                                                                  |
| --------- | ---------------------------------------------------------------------------------------------- |
| `RUNNING` | Its program runs                                                                               |
| `EXITED`  | Its program exited, and `exit_code` says how                                                   |
| `LOST`    | The supervisor stopped while the program ran, such as in a crash, and killed what was left of it when it started again. How it exited is not known |

## Start and stop of the supervisor

When the supervisor starts, it reads the record of each process. A process whose record says it runs ran when an
earlier run of the supervisor stopped without stopping it: the supervisor kills what still runs of it, and keeps it
as `LOST`. It then opens its socket, and only then starts the services, so a program that connects gets a supervisor
that is ready.

When the supervisor stops, it refuses every start with `UNAVAILABLE`, starts no process again, and stops every process
that runs, each with 10 s to stop by itself: the processes of programs first, all at once, then the services one
after the other, in the reverse of the order of the file. Then it closes its socket and deletes its file.

## Secrets

The arguments and the environment of a program may hold a password. The supervisor never logs, stores or returns
them, and an error about the services file never contains a value of the file.
