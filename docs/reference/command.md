# Command

```sh
cloudeko-supervisor <SERVICES_FILE> <DATA_DIR> <SOCKET>
```

| Argument          | What it is                                                                       |
| ----------------- | -------------------------------------------------------------------------------- |
| `<SERVICES_FILE>` | The [services file](services-file.md), `services.yaml`                           |
| `<DATA_DIR>`      | The folder of the processes. The supervisor creates it when it is missing        |
| `<SOCKET>`        | The path of the Unix domain socket to serve on. Its folder must exist            |

The supervisor runs until it gets `SIGINT` or `SIGTERM`. It then stops every process that runs, as
[Services and processes](../concepts/services-and-processes.md#start-and-stop-of-the-supervisor) describes. A second
signal while it stops ends it at once.

## Files

| File                                          | What it is                                                                |
| --------------------------------------------- | ------------------------------------------------------------------------- |
| `<DATA_DIR>/processes/<UUID>/process.pb`      | The record of a process, in a folder named by a random UUID, never by its ID. A folder without it is deleted when the supervisor starts |
| `<DATA_DIR>/processes/<UUID>/journal.<FIRST>` | The [journal](../concepts/the-journal.md) of the process, in files named by the sequence of their first entry |
| `<SOCKET>`                                    | The socket. The supervisor deletes a file left at this path before it starts, and deletes the socket when it stops |

A process and its journal stay until a program removes it.

## Exit codes

| Code | When                                         |
| ---- | -------------------------------------------- |
| `0`  | The supervisor stopped after a signal        |
| `1`  | The supervisor cannot start                  |
| `2`  | The arguments are not three paths            |
| `128` plus the number of the signal | A second signal came while the supervisor stopped |

## Start errors

When the supervisor cannot start, it prints one of these errors to the standard error stream and exits with `1`.
`<REASON>` is the error of the operating system, such as `No such file or directory`:

| Error                                                   | Cause                                                       |
| ------------------------------------------------------- | ----------------------------------------------------------- |
| `Services file '<SERVICES_FILE>' ...`, `Service '<NAME>' ...` | The services file is missing or wrong, as [Services file](services-file.md#errors) lists |
| `Data folder '<DATA_DIR>' cannot be created: <REASON>`  | `<DATA_DIR>` is a file, or its parent folder cannot be written |
| `Record '<FILE>' cannot be read: <REASON>`              | A `process.pb` cannot be read, is empty, or is not a record |
| `Socket '<SOCKET>' cannot be opened: <REASON>`          | The folder of the socket is missing, or the path has more than 106 bytes on Linux |
