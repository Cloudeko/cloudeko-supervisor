# Services file

The services file, `services.yaml`, names the services of the supervisor. It is a YAML mapping of each service's
name to its fields, in the order the services start:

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

| Field         | What it is                                                                                     |
| ------------- | ---------------------------------------------------------------------------------------------- |
| `program`     | The path of the program, relative to the folder of the file or absolute. Required              |
| `arguments`   | A list of the arguments after the program, which may be empty, `[]`. Required                  |
| `environment` | A mapping of the variables the program gets, over those of the supervisor's environment. It may be left out |

The name of a service is its process ID: names of 1 to 63 letters, digits, `.`, `_` and `-`, each starting with a
letter or a digit, joined by `/`, at most 253 in all. Every value is text: `8080`, `true` and `null` are the text
`8080`, `true` and `null`. A file with no services is `{}`.

Every service runs in the folder of the file, and the supervisor starts it again each time it exits, as
`RESTART_POLICY_ALWAYS` does for a process of a program. The supervisor reads the file once, when it starts.

## Errors

When the file is wrong, the supervisor does not start: it prints one of these errors and exits with `1`, before it
opens its socket. `<FILE>` is the path of the file, `<NAME>` the name of a service, and `<PROBLEM>` what the YAML
parser found. An error never contains a value of the file, which may be a password.

| Error                                                                  | Cause                                          |
| ---------------------------------------------------------------------- | ---------------------------------------------- |
| `Services file '<FILE>' cannot be read: <REASON>`                      | The file is missing or cannot be read          |
| `Services file '<FILE>' is empty.`                                     | The file is empty, or has only comments        |
| `Services file '<FILE>' is not valid YAML: <PROBLEM>, at line <L>, column <C>.` | The file is not YAML, or names a service twice |
| `Services file '<FILE>' is not a mapping of services.`                 | The file is a list or a text                   |
| `Service '<NAME>' is not a process ID: <RULE>`                         | A name has another form                        |
| `Service '<NAME>' of '<FILE>' is not a mapping.`                       | A service has no fields, or a text or a list in their place |
| `Service '<NAME>' of '<FILE>' has field '<FIELD>', which is not program, arguments or environment.` | A service has another field |
| `Service '<NAME>' of '<FILE>' has no program.`                         | `program` is missing, or has no value          |
| `Service '<NAME>' of '<FILE>' has a program that is not a path.`       | `program` is an empty text, a list or a mapping |
| `Service '<NAME>' of '<FILE>' has no arguments.`                       | `arguments` is missing, or has no value. An empty list is `[]` |
| `Service '<NAME>' of '<FILE>' has arguments that are not a list of text.` | `arguments` is not a list, or has a list or a mapping in it |
| `Service '<NAME>' of '<FILE>' has an environment that is not a mapping of text.` | `environment` has no value, is not a mapping, or has a value that is a list or a mapping |

A program that cannot start does not stop the supervisor: it logs why, and tries the service again, as
[Services and processes](../concepts/services-and-processes.md#services) describes.
