package de.pdinklag.mcstats.web;

import java.util.ArrayList;
import java.util.List;

import de.pdinklag.mcstats.LogWriter;

/** Captures log output so tests can assert on it. */
class CollectingLogWriter implements LogWriter {
    final List<String> lines = new ArrayList<>();
    final List<String> errors = new ArrayList<>();

    @Override
    public void writeLine(String line) {
        lines.add(line);
    }

    @Override
    public void writeError(String line, Throwable e) {
        errors.add(line + ": " + e);
    }
}
