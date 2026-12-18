# Process service

The supervisor serves the gRPC service `cloudeko.supervisor.v1.ProcessService`, defined in
[service.proto](../../proto/cloudeko/supervisor/v1/service.proto). Any program that can connect to the socket can
call it. The supervisor opens its socket only once it is ready, so when `GetStatus` returns, the supervisor is ready.

## Calls

| Call            | Request fields                                   | Response                    | What it does                                                    |
| --------------- | ------------------------------------------------ | --------------------------- | --------------------------------------------------------------- |
| `GetStatus`     | None                                             | `GetStatusResponse`         | Returns the version, and how many processes run and exited      |
| `StartProcess`  | `id`, `command_line`, `logged_streams`           | `Process`                   | Starts a program, and returns its process once it runs          |
| `WaitProcess`   | `id`                                             | `Process`                   | Returns a process once it does not run, at once when it does not |
| `StopProcess`   | `id`, `timeout`                                  | `Process`                   | Asks a process to stop, and kills what is left of it after the timeout |
| `ListProcesses` | None                                             | `processes`                 | Lists every process, running or not, sorted by ID               |
| `RemoveProcess` | `id`                                             | None                        | Forgets a process that does not run, and deletes its journal    |
| `TailLogs`      | `id`, `streams`, `last_lines` or `after_sequence`, `follow` | A stream of `TailLogsResponse` | Sends the entries of the journal of a process        |

[Services and processes](../concepts/services-and-processes.md) and [The journal](../concepts/the-journal.md) say how
they behave.

## Messages

| Message             | Fields                                                                                    |
| ------------------- | ----------------------------------------------------------------------------------------- |
| `CommandLine`       | `program`, an absolute path. `arguments`. `environment`, the variables the program gets over those of the supervisor. `working_folder`, an absolute path |
| `Process`           | `id`, `state`, `pid` and `started_at` of its last run, `exit_code` once it exited, `ended_at` once it exited or was found lost |
| `GetStatusResponse` | `version`, `running_processes`, `exited_processes`                                        |
| `TailLogsResponse`  | `entry`, a `LogEntry`, or `gap`, a `LogGap`                                               |
| `LogEntry`          | `sequence`, `stream`, `time`, `data`, the line without its newline, `partial`, `dropped_lines` |
| `LogGap`            | `first_sequence` and `last_sequence` of the entries that are missing                      |

A `Process` never has the arguments or the environment of its program.

## Errors of a call

`<ID>` is the ID of the request, and `<REASON>` the error of the operating system.

| Call                                                  | Status                | Message                                                   | When                                             |
| ----------------------------------------------------- | --------------------- | --------------------------------------------------------- | ------------------------------------------------ |
| `StartProcess`                                        | `INVALID_ARGUMENT`    | `'<ID>' is not a process ID: names of 1 to 63 letters, digits, '.', '_' and '-', each starting with a letter or a digit, joined by '/', at most 253 in all.` | The ID has another form |
| `StartProcess`                                        | `INVALID_ARGUMENT`    | `Program '<PROGRAM>' is not an absolute path.`            | The program is relative or missing               |
| `StartProcess`                                        | `INVALID_ARGUMENT`    | `Working folder '<FOLDER>' is not an absolute path.`      | The working folder is relative or missing        |
| `StartProcess`, `TailLogs`                            | `INVALID_ARGUMENT`    | `The request names an unspecified stream.`                | A stream is `LOG_STREAM_UNSPECIFIED`             |
| `StartProcess`                                        | `ALREADY_EXISTS`      | `Process '<ID>' is a service.`                            | The services file names the ID                   |
| `StartProcess`                                        | `ALREADY_EXISTS`      | `Process '<ID>' runs.`                                    | A process of the ID runs                         |
| `StartProcess`                                        | `FAILED_PRECONDITION` | `Process '<ID>' cannot start: <REASON>`                   | The program does not exist or cannot be run      |
| `StartProcess`                                        | `UNAVAILABLE`         | `The supervisor stops.`                                   | The supervisor got a signal to stop              |
| `WaitProcess`, `StopProcess`, `RemoveProcess`, `TailLogs` | `NOT_FOUND`       | `Process '<ID>' does not exist.`                          | The supervisor has no process of the ID          |
| `StopProcess`                                         | `INVALID_ARGUMENT`    | `The request has no timeout.`                             | `timeout` is missing                             |
| `StopProcess`                                         | `INVALID_ARGUMENT`    | `The request has timeout <DURATION>.`                     | `timeout` is negative                            |
| `StopProcess`, `RemoveProcess`                        | `FAILED_PRECONDITION` | `Process '<ID>' is a service, which the supervisor runs.` | The services file names the ID                   |
| `RemoveProcess`                                       | `FAILED_PRECONDITION` | `Process '<ID>' runs.`                                    | The process runs                                 |
| `TailLogs`                                            | `INVALID_ARGUMENT`    | `The request names no stream.`                            | `streams` is empty                               |
| `TailLogs`                                            | `INVALID_ARGUMENT`    | `The request has no start.`                               | Neither `last_lines` nor `after_sequence` is set |
| `TailLogs`                                            | `INVALID_ARGUMENT`    | `The request has <N> last lines.`                         | `last_lines` is negative                         |
| `TailLogs`                                            | `INVALID_ARGUMENT`    | `The request has sequence <N>.`                           | `after_sequence` is negative                     |
| `TailLogs`                                            | `OUT_OF_RANGE`        | `Sequence <N> is past the last entry, <LAST>.`            | `after_sequence` is past the last entry          |
| Any                                                   | `INTERNAL`            | `<REASON>`                                                | The data folder cannot be read or written        |

An error never contains the arguments or the environment of a program.

## Limits

| Limit                         | Value                                     |
| ----------------------------- | ----------------------------------------- |
| Process ID                    | At most 253 characters, names of 1 to 63  |
| Entry of the journal          | At most 16 KiB of a line                  |
| Journal of a process          | 10 files of 10 MiB                        |
| Path of the socket, on Linux  | At most 106 bytes                         |
