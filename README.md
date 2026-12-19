# Cloudeko Supervisor

The root process of a machine, over gRPC on a Unix domain socket. It starts the services that `services.yaml` names,
and starts each one again when it exits. A program can ask it to run other processes, and to start each one again
when it exits, never, or only when it fails. It keeps the output of every process in a journal, reports when a process
exits, and stops the processes when the program that started them asks.
The supervisor works the same way on Linux, macOS and Windows.

## Get started

Write a `services.yaml` that names each service, in the order they start, with its program, its arguments, and the
environment variables it gets on top of the supervisor's own:

```yaml
database:
  program: bin/database
  arguments: [--data, data/database]
web:
  program: /usr/bin/web-server
  arguments: [--port, '8080']
  environment:
    LOG_LEVEL: debug
```

Each service runs in the folder of `services.yaml`, and a relative program is found from there. A service counts as
started as soon as its program runs. When it exits, the supervisor starts it again after 1 s, then waits twice as long
each time, up to 1 min. A run of 1 min or longer resets the wait to 1 s. The supervisor reads the file once, when it
starts.

Start the supervisor with `services.yaml`, its data folder and the path of its socket:

```sh
cloudeko-supervisor /etc/cloudeko/services.yaml /var/lib/cloudeko/supervisor /var/lib/cloudeko/supervisor/supervisor.sock
```

The supervisor keeps each process in `/var/lib/cloudeko/supervisor/processes/`, with its record and its journal. On
`SIGINT` or `SIGTERM`, or Ctrl+C on Windows, it stops the processes that programs started, then the services in
reverse order, and exits with code 0.

The supervisor serves `cloudeko.supervisor.v1.ProcessService` on the socket. A service is a process whose ID is its
name. A program can wait for it and tail its logs, but cannot stop or remove it.

| Call            | What it does                                                                    |
| --------------- | ------------------------------------------------------------------------------- |
| `GetStatus`     | Returns the version, and how many processes the supervisor keeps                |
| `StartProcess`  | Starts a program as the process of an ID, with the policy to start it again     |
| `WaitProcess`   | Returns a process once it is no longer running                                  |
| `StopProcess`   | Ends the restarts of a process, asks it to stop, then kills what is left of it  |
| `ListProcesses` | Lists every process, running or not, sorted by ID                               |
| `RemoveProcess` | Forgets a process that is not running, ends its restarts, deletes its output    |
| `TailLogs`      | Sends the lines of a process from a point of its journal, then each new one     |

The restart policy of `StartProcess` is required: `RESTART_POLICY_NEVER`, `RESTART_POLICY_ALWAYS`, or
`RESTART_POLICY_ON_FAILURE`, which starts the process again only after an exit code other than 0. Each start again
waits as the start of a service does, and `restarts` of the process counts them. A stop or a removal of the process ends
its restarts, and so does a stop of the supervisor.

The supervisor never logs, stores or returns the arguments or the environment of a program, as they may hold a
password.

Each release has the native binary for Linux on x64 and arm64 and Windows on x64, in an archive with the binary at
its top level: `cloudeko-supervisor-linux-x64.tar.gz`, `cloudeko-supervisor-linux-arm64.tar.gz` and `cloudeko-supervisor-windows-x64.zip`.

## Modules

| Module                    | What it has                                                                  |
| ------------------------- | ---------------------------------------------------------------------------- |
| `cloudeko-supervisor-api` | The protocol in [proto/](proto/), its Java messages and Vert.x gRPC stubs    |
| `cloudeko-supervisor`     | The supervisor and its native binary                                         |

## Documentation

- Concept: [Services and processes](docs/concepts/services-and-processes.md)
- Concept: [The journal](docs/concepts/the-journal.md)
- How to: [Call the supervisor from Java](docs/how-to/call-the-supervisor-from-java.md)
- How to: [Build the native image](docs/how-to/build-the-native-image.md)
- Reference: [Process service](docs/reference/process-service.md)
- Reference: [Services file](docs/reference/services-file.md)
- Reference: [Command](docs/reference/command.md)

## Run the tests

Java 25 and Maven 3.9 or later:

```sh
mvn verify
```

## License

[Apache License 2.0](LICENSE)
