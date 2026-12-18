# Services and processes

The supervisor runs processes. A process is a program and every process it starts, kept under an ID. The supervisor
starts it, keeps its output, reports its exit, and keeps all of it after it exited, across restarts of the
supervisor, until it is removed. There are two kinds of process, served by the same calls.

## Services

A service is a process that the [services file](../reference/services-file.md) names, and its ID is its name. The
supervisor starts every service when it starts, in the order of the file, and does not wait for one to be ready
before it starts the next. A service counts as started once its program runs.

When a service exits, or its program cannot start, the supervisor starts it again after a delay. The delay is 1 s,
and doubles at each start up to 1 min. A run of 1 min or longer sets it back to 1 s. The supervisor never gives up,
so a service whose program is missing is tried once a minute until the supervisor stops. It logs each exit with its
code, and each failed start with its reason.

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

The supervisor never starts such a process again on its own. Whether it runs again is the program's decision: a
`StartProcess` under the ID of a process that exited is its next run, and its journal goes on. A start under the ID
of a process that runs fails with `ALREADY_EXISTS`.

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

When the supervisor stops, it refuses every start with `UNAVAILABLE`, starts no service again, and stops every process
that runs, each with 10 s to stop by itself: the processes of programs first, all at once, then the services one
after the other, in the reverse of the order of the file. Then it closes its socket and deletes its file.

## Secrets

The arguments and the environment of a program may hold a password. The supervisor never logs, stores or returns
them, and an error about the services file never contains a value of the file.
