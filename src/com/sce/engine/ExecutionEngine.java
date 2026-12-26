package com.sce.engine;

import com.sce.io.FileHandler;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * ExecutionEngine
 *
 * The Concurrency Engine's core process manager. Responsible for
 * spawning javac/java as external OS processes via ProcessBuilder,
 * draining their output streams safely, and enforcing a hard wall-clock
 * execution deadline via a watchdog thread.
 *
 * THREAD SAFETY: this class holds no per-evaluation mutable state as
 * instance fields — every piece of evaluation-specific state (the
 * Process handle, the timedOut flag, the gobbler Futures) is local to
 * the compile()/execute() call stack. This means a single ExecutionEngine
 * instance can be safely shared and invoked concurrently, from multiple
 * threads, by the AI UI Controller — concurrent calls are isolated from
 * one another and are only rate-limited by the shared bounded thread pool.
 *
 * DEADLOCK PREVENTION (see project SRS, Section 4.2, for full rationale):
 *  - A bounded ExecutorService caps the number of concurrent native
 *    processes and gobbler threads, preventing resource exhaustion
 *    under load (hold-and-wait mitigation).
 *  - stdout and stderr are ALWAYS drained on two independent threads,
 *    never sequentially on one, which is the standard fix for the
 *    ProcessBuilder pipe-buffer deadlock (a child process blocks
 *    writing once its OS pipe buffer fills, if nobody is reading it).
 *  - The watchdog thread is a daemon thread, so an abandoned or
 *    never-completing evaluation can never prevent JVM shutdown.
 *
 * @author Smart Code Evaluator Team
 */
public class ExecutionEngine {

    /** Maximum number of concurrent native processes / gobbler tasks. */
    private static final int POOL_SIZE = 16;

    /** Hard wall-clock deadline for a single execution, in milliseconds. */
    private static final long EXECUTION_TIMEOUT_MS = envLong("EXEC_TIMEOUT_MS", 10000L);

    private static final long COMPILE_TIMEOUT_SECONDS = 30L;

    private static long envLong(String name, long fallback) {
        try {
            long value = Long.parseLong(System.getenv(name));
            return value > 0 ? value : fallback;
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    /** Grace period allowed for gobbler threads to finish flushing captured
     *  output after the underlying process has already exited or been killed. */
    private static final long STREAM_DRAIN_GRACE_SECONDS = 5L;

    private final ExecutorService pool;
    private final FileHandler fileHandler;

    /**
     * Constructs an ExecutionEngine with a bounded, daemon-backed thread
     * pool. Pool threads are marked as daemon threads as a defensive
     * measure (belt-and-suspenders alongside the explicitly-required
     * daemon watchdog thread in execute()) so that even if shutdown()
     * is never called, an idle pool cannot by itself keep the JVM alive.
     */
    public ExecutionEngine() {
        AtomicInteger threadCounter = new AtomicInteger(1);
        ThreadFactory daemonFactory = runnable -> {
            Thread t = new Thread(runnable, "sce-engine-worker-" + threadCounter.getAndIncrement());
            t.setDaemon(true);
            return t;
        };
        this.pool = Executors.newFixedThreadPool(POOL_SIZE, daemonFactory);
        this.fileHandler = new FileHandler();
    }

    /**
     * Compiles the given Java source file by invoking javac as an external
     * process. Compiler diagnostics (stdout and stderr combined) are
     * captured and returned regardless of whether compilation succeeded —
     * a non-zero javac exit code is normal, expected behavior here and is
     * represented as CompileResult(false, ...), NOT as a thrown exception.
     *
     * @param sourceFile the .java file to compile; must exist and its
     *                    filename must match its public class name
     * @return a CompileResult describing success/failure and diagnostic output
     * @throws EvaluationException if javac itself could not be launched,
     *                              or its output streams could not be drained
     *                              (i.e., an engine-level failure, not a
     *                              student-code compilation failure)
     * @throws IllegalArgumentException if sourceFile is null or does not exist
     */
    public CompileResult compile(Path sourceFile) {
        if (sourceFile == null || !Files.isRegularFile(sourceFile)) {
            throw new IllegalArgumentException(
                "compile: sourceFile must be an existing, regular .java file."
            );
        }

        return runCompiler(sourceFile, java.util.List.of(
                jdkTool("javac"), "-J-Xmx256m", "-J-XX:TieredStopAtLevel=1", "-J-XX:+UseSerialGC", "-proc:none", "-encoding", "UTF-8", "-d", ".",
                sourceFile.getFileName().toString()), COMPILE_TIMEOUT_SECONDS);
    }

    /** Compiles C or C++, or checks Python syntax. A slow server needs longer for C++ headers. */
    public CompileResult compile(Path sourceFile, Language language) {
        return runCompiler(sourceFile, language.compileCommand(), 90L);
    }

    private CompileResult runCompiler(Path sourceFile, java.util.List<String> command, long timeoutSeconds) {
        Path workspace = sourceFile.getParent();
        ProcessBuilder builder = Sandbox.command(workspace, command);

        Process process;
        try {
            Sandbox.openWorkspace(workspace);
            process = builder.start();
            process.getOutputStream().close();
        } catch (IOException e) {
            throw new EvaluationException(
                Stage.COMPILE,
                "Failed to start " + command.get(0) + " for '" + sourceFile + "'. Is it installed and on PATH?",
                e
            );
        }

        final Process compileProcess = process;
        Future<String> stdoutFuture = pool.submit(() -> fileHandler.readStream(compileProcess.getInputStream()));
        Future<String> stderrFuture = pool.submit(() -> fileHandler.readStream(compileProcess.getErrorStream()));

        int exitCode;
        try {
            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                return new CompileResult(false, "Compilation took longer than "
                        + timeoutSeconds + " seconds and was stopped.");
            }
            exitCode = process.exitValue();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            process.destroyForcibly();
            throw new EvaluationException(
                Stage.COMPILE,
                "Compilation was interrupted while waiting for javac to exit.",
                e
            );
        }

        String stdout;
        String stderr;
        try {
            stdout = stdoutFuture.get(STREAM_DRAIN_GRACE_SECONDS, TimeUnit.SECONDS);
            stderr = stderrFuture.get(STREAM_DRAIN_GRACE_SECONDS, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new EvaluationException(Stage.COMPILE, "Interrupted while draining javac output.", e);
        } catch (ExecutionException | TimeoutException e) {
            throw new EvaluationException(Stage.COMPILE, "Failed to drain javac output streams.", e);
        }

        String combinedOutput = stdout.isEmpty() ? stderr
                : (stderr.isEmpty() ? stdout : stdout + "\n" + stderr);

        return new CompileResult(exitCode == 0, combinedOutput);
    }

    /**
     * Executes the compiled class named by className, using workspace as
     * both the working directory and the classpath. Enforces a hard
     * wall-clock timeout of {@link #EXECUTION_TIMEOUT_MS} via a dedicated
     * daemon watchdog thread — if the process has not completed by the
     * deadline (e.g., the student's program contains an infinite loop),
     * it is forcibly terminated and the returned ExecResult carries the
     * reserved -1 timeout exit code.
     *
     * @param workspace  the directory containing the compiled .class files;
     *                    used as both the process working directory and classpath
     * @param className   the fully-qualified name of the class containing main()
     * @return an ExecResult describing the exit code, stdout, and stderr —
     *          exitCode == -1 indicates a watchdog-enforced timeout
     * @throws EvaluationException if the java process could not be launched,
     *                              its streams could not be drained, or the
     *                              execution thread was interrupted
     * @throws IllegalArgumentException if workspace or className is invalid
     */
    public ExecResult execute(Path workspace, String className) {
        return execute(workspace, className, "");
    }

    /** Same as above, feeding {@code stdin} to the program and then closing its input. */
    public ExecResult execute(Path workspace, String className, String stdin) {
        if (workspace == null || !Files.isDirectory(workspace)) {
            throw new IllegalArgumentException("execute: workspace must be an existing directory.");
        }
        if (className == null || className.trim().isEmpty()) {
            throw new IllegalArgumentException("execute: className must not be null or blank.");
        }

        ProcessBuilder builder = Sandbox.command(workspace, java.util.List.of(
                jdkTool("java"), "-Xmx256m", "-Dfile.encoding=UTF-8", "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8",
                "-cp", workspace.toString(), className));

        Process process;
        try {
            process = builder.start();
        } catch (IOException e) {
            throw new EvaluationException(
                Stage.RUNTIME,
                "Failed to start JVM process for class '" + className + "'. " +
                "Verify that the 'java' binary is available on PATH.",
                e
            );
        }

        final Process execProcess = process;

        // Written on its own thread so a program that never reads cannot block us.
        Thread feeder = new Thread(() -> {
            try (var in = execProcess.getOutputStream()) {
                if (stdin != null) {
                    in.write(stdin.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                }
            } catch (IOException ignored) {
                // The program exited without reading all of its input.
            }
        }, "sce-stdin");
        feeder.setDaemon(true);
        feeder.start();
        final AtomicBoolean timedOut = new AtomicBoolean(false);

        // --- Watchdog / timer thread -----------------------------------
        // Races against the process: sleeps for the configured deadline,
        // then forcibly kills the process if it is still alive. Marked as
        // a daemon thread per project convention so an abandoned or
        // never-terminating evaluation can never block JVM shutdown.
        Thread watchdog = new Thread(() -> {
            try {
                Thread.sleep(EXECUTION_TIMEOUT_MS);
                if (execProcess.isAlive()) {
                    timedOut.set(true);
                    execProcess.descendants().forEach(ProcessHandle::destroyForcibly);
                    execProcess.destroyForcibly();
                }
            } catch (InterruptedException e) {
                // Interrupted deliberately by the main execution thread
                // below once the process has already finished naturally —
                // this is the expected, non-error path, so we simply let
                // the watchdog thread exit without killing anything.
                Thread.currentThread().interrupt();
            }
        }, "sce-watchdog-" + className);
        watchdog.setDaemon(true);
        watchdog.start();

        // --- Stream gobbling ---------------------------------------------
        // stdout and stderr MUST be drained on two independent threads to
        // avoid the ProcessBuilder pipe-buffer deadlock: if only one thread
        // read both streams sequentially, a process that fills the stderr
        // pipe buffer while this thread is still blocked reading stdout
        // would stall forever.
        Future<String> stdoutFuture = pool.submit(() -> fileHandler.readStream(execProcess.getInputStream()));
        Future<String> stderrFuture = pool.submit(() -> fileHandler.readStream(execProcess.getErrorStream()));

        int exitCode;
        try {
            exitCode = process.waitFor();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            process.destroyForcibly();
            watchdog.interrupt();
            throw new EvaluationException(
                Stage.RUNTIME,
                "Execution was interrupted while waiting for the JVM process to exit.",
                e
            );
        } finally {
            // The process has exited (naturally or via destroyForcibly()).
            // Interrupt the watchdog so it does not needlessly sleep out
            // its full timeout window before exiting on its own.
            watchdog.interrupt();
        }

        String stdout;
        String stderr;
        try {
            stdout = stdoutFuture.get(STREAM_DRAIN_GRACE_SECONDS, TimeUnit.SECONDS);
            stderr = stderrFuture.get(STREAM_DRAIN_GRACE_SECONDS, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new EvaluationException(Stage.RUNTIME, "Interrupted while draining process output.", e);
        } catch (ExecutionException | TimeoutException e) {
            throw new EvaluationException(Stage.RUNTIME, "Failed to drain process output streams.", e);
        }

        if (timedOut.get()) {
            String timeoutNote = "Execution exceeded the configured timeout of "
                    + EXECUTION_TIMEOUT_MS + "ms and was forcibly terminated.";
            String stderrWithNote = stderr.isEmpty() ? timeoutNote : stderr + "\n" + timeoutNote;
            return new ExecResult(ExecResult.TIMEOUT_EXIT_CODE, stdout, stderrWithNote);
        }

        return new ExecResult(exitCode, stdout, stderr);
    }

    /**
     * Gracefully shuts down the internal thread pool. Should be called
     * once during application shutdown (e.g., from the AI UI Controller's
     * window-closing handler). Not calling this is not catastrophic —
     * pool threads are daemon threads — but graceful shutdown avoids
     * abruptly cancelling any in-flight gobbler task.
     */
    private static final long INTERACTIVE_WALL_MS = 120_000L;

    private static String jdkTool(String name) {
        return Path.of(System.getProperty("java.home"), "bin", name).toString();
    }

    /** Runs a program with a live console. Time spent waiting for typing is allowed, CPU time is limited. */
    public ExecResult executeInteractive(Path workspace, String className, InteractiveSession session) {
        try {
            Path launcher = workspace.resolve("com/sce/engine/Launcher.class");
            Files.createDirectories(launcher.getParent());
            try (var in = Launcher.class.getResourceAsStream("Launcher.class")) {
                Files.copy(in, launcher);
            }
            return runLive(workspace, java.util.List.of(
                    jdkTool("java"), "-Xmx256m", "-XX:+UseSerialGC", "-Dfile.encoding=UTF-8",
                    "-cp", workspace.toString(), "com.sce.engine.Launcher", className), session);
        } catch (IOException e) {
            throw new EvaluationException(Stage.RUNTIME, "Failed to run '" + className + "'.", e);
        }
    }

    /** Runs a compiled C/C++ program or a Python script with a live console. */
    public ExecResult executeInteractive(Path workspace, Language language, InteractiveSession session) {
        return runLive(workspace, language.runCommand(workspace), session);
    }

    private ExecResult runLive(Path workspace, java.util.List<String> command, InteractiveSession session) {
        try {
            Process process = Sandbox.command(workspace, command).start();
            session.attach(process.getOutputStream());
            StringBuilder errors = new StringBuilder();
            Thread out = pump(process.getInputStream(), session, null);
            Thread err = pump(process.getErrorStream(), session, errors);

            String killed = null;
            long start = System.currentTimeMillis();
            while (!process.waitFor(100, TimeUnit.MILLISECONDS)) {
                long cpu = process.info().totalCpuDuration().map(java.time.Duration::toMillis).orElse(0L);
                if (session.stopRequested() || session.abandoned()) {
                    killed = "Program was stopped.";
                } else if (cpu > EXECUTION_TIMEOUT_MS) {
                    killed = "Program used more than " + EXECUTION_TIMEOUT_MS + "ms of CPU time and was terminated.";
                } else if (System.currentTimeMillis() - start > INTERACTIVE_WALL_MS) {
                    killed = "Program ran for more than 2 minutes and was terminated.";
                }
                if (killed != null) {
                    process.descendants().forEach(ProcessHandle::destroyForcibly);
                    process.destroyForcibly();
                    process.waitFor();
                    break;
                }
            }
            out.join(2000);
            err.join(2000);
            session.endInput();
            String stderr;
            synchronized (errors) {
                stderr = errors.toString().replace("\r\n", "\n").stripTrailing();
            }
            String stdout = session.transcript().replace("\r\n", "\n");
            if (killed != null) {
                return new ExecResult(ExecResult.TIMEOUT_EXIT_CODE, stdout,
                        stderr.isEmpty() ? killed : stderr + "\n" + killed);
            }
            if (stderr.isEmpty() && process.exitValue() > 128) {
                stderr = "Program crashed (exit code " + process.exitValue()
                        + (process.exitValue() == 139 ? ", segmentation fault" : "") + ").";
            }
            return new ExecResult(process.exitValue(), stdout, stderr);
        } catch (IOException e) {
            throw new EvaluationException(Stage.RUNTIME, "Failed to start the program.", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new EvaluationException(Stage.RUNTIME, "Execution was interrupted.", e);
        }
    }

    /** Copies a process stream to the console (errors are also collected separately). */
    private Thread pump(java.io.InputStream stream, InteractiveSession session, StringBuilder errors) {
        Thread thread = new Thread(() -> {
            try (var reader = new java.io.InputStreamReader(stream, java.nio.charset.StandardCharsets.UTF_8)) {
                char[] chunk = new char[2048];
                int read;
                while ((read = reader.read(chunk)) != -1) {
                    String text = new String(chunk, 0, read).replace("\r", "");
                    if (errors == null) {
                        session.append(text);
                    } else {
                        synchronized (errors) {
                            errors.append(text, 0, Math.min(text.length(), 100_000 - errors.length()));
                        }
                    }
                }
            } catch (IOException ignored) {
                // The process was killed.
            }
        }, "sce-console");
        thread.setDaemon(true);
        thread.start();
        return thread;
    }

    public void shutdown() {
        pool.shutdown();
        try {
            if (!pool.awaitTermination(5, TimeUnit.SECONDS)) {
                pool.shutdownNow();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            pool.shutdownNow();
        }
    }
}