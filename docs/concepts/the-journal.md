# The journal

The supervisor keeps the output of each process in its journal: one entry for each line of its stdout and stderr, in
the order they came. The journal goes on across the runs of its process and the restarts of the supervisor, and
`TailLogs` reads it.

## Entries

Each entry has its `stream`, the `time` the supervisor read the line, the line as `data`, and a `sequence`. The
sequence is 1 for the first line the process ever wrote, then one more for each line of either stream. It never goes
back, so a program that knows the last sequence it read can go on from there.

A line ends at `\n` or `\r\n`, on every platform, and an entry has the line without them. A `\r` that no `\n`
follows ends no line, and stays in it, as a program redraws a line of progress with it. A line longer than 16 KiB is
cut into entries of 16 KiB, each `partial`, and so is the last line of a stream that ended without a newline.

When the supervisor cannot write a line, such as when the disk is full, it drops it, and the next entry of that
stream says how many lines it dropped in `dropped_lines`.

## Files

The journal is files of 10 MiB in the folder of the process, each named by the sequence of its first entry. The
supervisor keeps 10 of them, and deletes the oldest when it starts the eleventh, so a process keeps about 100 MiB of
output. A crash of the supervisor can leave part of an entry at the end of the last file. The next run of the process
cuts it off before it writes.

## Tail

`TailLogs` sends the entries of the streams the request names, from a start the request gives:

| Start            | The entries it sends first                                                              |
| ---------------- | --------------------------------------------------------------------------------------- |
| `last_lines`     | The last entries that are kept, as `tail -n` does. 0 sends none, only what comes        |
| `after_sequence` | The entries after this sequence: 0 for all that are kept, or the last one a broken tail got |

Without `follow`, the tail ends at the last entry that is kept. With `follow`, it goes on with what the process
writes, as `tail -f` does, and ends once the process does not run and every entry is sent.

A tail sends at the pace of the program that reads it, and never leaves out an entry because the program is slow.
Only entries that cannot be read are left out: those of the oldest file once it was deleted, and those of a file that
is broken.
A `LogGap` in their place says which sequences are missing, and the tail goes on with the next entry that is kept.

## The supervisor's log

`logged_streams` of `StartProcess` names the streams whose lines also go to the log of the supervisor, one record
for each entry. A service logs none.
