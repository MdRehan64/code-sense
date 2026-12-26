package com.sce.engine;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

/** Live console of one running program: its output so far, and a way to type into it. */
public final class InteractiveSession {
    private static final int MAX_CHARS = 100_000;

    private final StringBuilder console = new StringBuilder();
    private OutputStream input;
    private boolean closed;
    private volatile boolean stopRequested;
    private volatile long lastPoll = System.currentTimeMillis();

    synchronized void attach(OutputStream processInput) {
        input = processInput;
    }

    synchronized void append(String text) {
        int room = MAX_CHARS - console.length();
        if (room > 0) {
            console.append(text, 0, Math.min(text.length(), room));
            notifyAll();
        }
    }

    /** Sends one line to the program and echoes it in the console, like a terminal. */
    public synchronized boolean type(String line) {
        if (input == null || closed) {
            return false;
        }
        try {
            input.write((line + "\n").getBytes(StandardCharsets.UTF_8));
            input.flush();
        } catch (IOException e) {
            return false;
        }
        append(line + "\n");
        return true;
    }

    /** End of input, for programs that read until there is nothing left. */
    public synchronized void endInput() {
        closed = true;
        try {
            if (input != null) {
                input.close();
            }
        } catch (IOException ignored) {
            // The program has already exited.
        }
    }

    /** Waits briefly for new output, then returns everything after position {@code from}. */
    public synchronized String readFrom(int from, long waitMillis) throws InterruptedException {
        lastPoll = System.currentTimeMillis();
        if (console.length() <= from && waitMillis > 0) {
            wait(waitMillis);
        }
        return console.substring(Math.min(Math.max(from, 0), console.length()));
    }

    synchronized String transcript() {
        return console.toString();
    }

    public void stop() {
        stopRequested = true;
    }

    boolean stopRequested() {
        return stopRequested;
    }

    boolean abandoned() {
        return System.currentTimeMillis() - lastPoll > 20_000;
    }
}
