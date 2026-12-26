package com.sce.engine;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Limits what submitted code can reach. The environment (which holds the API key)
 * is always removed. With SANDBOX=1 (Linux, server running as root) the code also
 * runs as the unprivileged "nobody" user, so it cannot read the server's memory,
 * environment or database. Network access is NOT blocked.
 */
public final class Sandbox {

    public static final boolean ENABLED = "1".equals(System.getenv("SANDBOX"));

    private static int active;

    public static synchronized void enter() {
        active++;
    }

    /** Leftover processes are killed only when no other evaluation is running. */
    public static synchronized void exit() {
        if (--active == 0) {
            killLeftovers();
        }
    }

    private Sandbox() {
    }

    static ProcessBuilder command(Path workspace, List<String> command) {
        List<String> full = new ArrayList<>();
        if (ENABLED) {
            full.addAll(List.of("setpriv", "--reuid=65534", "--regid=65534", "--clear-groups",
                    "prlimit", "--nproc=256", "--fsize=10485760", "--"));
        }
        full.addAll(command);
        ProcessBuilder builder = new ProcessBuilder(full);
        builder.directory(workspace.toFile());
        Map<String, String> env = builder.environment();
        env.keySet().removeIf(key -> !List.of("PATH", "SYSTEMROOT", "TEMP", "TMP").contains(key.toUpperCase()));
        return builder;
    }

    static void openWorkspace(Path workspace) throws IOException {
        if (ENABLED) {
            Files.setPosixFilePermissions(workspace, PosixFilePermissions.fromString("rwxrwxrwx"));
        }
    }

    /** Kills anything a submission left running. */
    private static void killLeftovers() {
        if (ENABLED) {
            ProcessHandle.allProcesses()
                    .filter(p -> p.info().user().map("nobody"::equals).orElse(false))
                    .forEach(ProcessHandle::destroyForcibly);
        }
    }

    /** Called at startup: fail loudly rather than run unprotected. */
    public static void verify() throws IOException, InterruptedException {
        if (ENABLED) {
            int code = command(Path.of("/tmp"), List.of("true")).inheritIO().start().waitFor();
            if (code != 0) {
                throw new IOException("SANDBOX=1 but setpriv/prlimit cannot be used (run the server as root on Linux).");
            }
        }
    }
}
