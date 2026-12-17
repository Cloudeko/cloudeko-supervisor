package dev.cloudeko.supervisor.logging.impl;

import dev.cloudeko.supervisor.api.v1.LogEntry;
import java.util.List;

/**
 * Entries read from a journal file.
 *
 * @param entries the entries, in the order of the file
 * @param position the position after the last whole record read
 */
public record JournalRead(List<LogEntry> entries, long position) {
}
