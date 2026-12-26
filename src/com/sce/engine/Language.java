package com.sce.engine;

import java.util.ArrayList;
import java.util.List;

/**
 * The non-Java languages. The source file name (main.c, main.cpp, main.py) is used as the
 * record's "class name"; a dot is not legal in a Java class name, so the two never collide.
 */
public enum Language {
    C("main.c"), CPP("main.cpp"), PYTHON("main.py");

    private static final boolean WINDOWS = System.getProperty("os.name").startsWith("Windows");

    public final String fileName;

    Language(String fileName) {
        this.fileName = fileName;
    }

    /** @return the language for a name such as "cpp", or null for Java and unknown names. */
    public static Language fromId(String id) {
        for (Language language : values()) {
            if (language.name().equalsIgnoreCase(id)) {
                return language;
            }
        }
        return null;
    }

    /** @return the language of a stored record name, or null if it is a Java class. */
    public static Language fromFileName(String name) {
        for (Language language : values()) {
            if (language.fileName.equals(name)) {
                return language;
            }
        }
        return null;
    }

    List<String> compileCommand() {
        String output = WINDOWS ? "prog.exe" : "prog";
        return switch (this) {
            case C -> List.of("gcc", "-std=gnu17", "-o", output, fileName, "-lm");
            case CPP -> List.of("g++", "-std=gnu++17", "-o", output, fileName);
            case PYTHON -> List.of(WINDOWS ? "python" : "python3", "-m", "py_compile", fileName);
        };
    }

    List<String> runCommand(java.nio.file.Path workspace) {
        List<String> command = new ArrayList<>();
        if (Sandbox.ENABLED) {
            command.addAll(List.of("prlimit", "--as=" + 384 * 1024 * 1024, "--"));
        }
        if (this == PYTHON) {
            command.addAll(List.of(WINDOWS ? "python" : "python3", "-u", fileName));
        } else {
            // Without this, C output to a pipe is buffered and prompts appear only after input.
            if (!WINDOWS) {
                command.addAll(List.of("stdbuf", "-o0", "-e0"));
            }
            command.add(workspace.resolve(WINDOWS ? "prog.exe" : "prog").toAbsolutePath().toString());
        }
        return command;
    }
}
