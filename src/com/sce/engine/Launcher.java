package com.sce.engine;

import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.PrintStream;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;

/**
 * Starts the user's class with unbuffered output, so a prompt printed with
 * print() is visible before the program waits for input. Copied into the
 * workspace, so it must stay a single class file with no dependencies.
 */
public final class Launcher {
    public static void main(String[] args) throws Throwable {
        System.setOut(new PrintStream(new FileOutputStream(FileDescriptor.out), true, "UTF-8"));
        System.setErr(new PrintStream(new FileOutputStream(FileDescriptor.err), true, "UTF-8"));
        try {
            Class<?> type = Class.forName(args[0]);
            Method main;
            Object[] parameters;
            try {
                main = type.getDeclaredMethod("main", String[].class);
                parameters = new Object[] {new String[0]};
            } catch (NoSuchMethodException e) {
                main = type.getDeclaredMethod("main");
                parameters = new Object[0];
            }
            main.setAccessible(true);
            Object target = null;
            if (!Modifier.isStatic(main.getModifiers())) {
                var constructor = type.getDeclaredConstructor();
                constructor.setAccessible(true);
                target = constructor.newInstance();
            }
            main.invoke(target, parameters);
        } catch (InvocationTargetException | ExceptionInInitializerError e) {
            Throwable cause = e.getCause() == null ? e : e.getCause();
            // Hide the launcher's own frames from the stack trace.
            cause.setStackTrace(Arrays.stream(cause.getStackTrace())
                    .filter(f -> !f.getClassName().startsWith("com.sce.engine.Launcher")
                            && !f.getClassName().startsWith("jdk.internal.reflect")
                            && !f.getClassName().startsWith("java.lang.reflect"))
                    .toArray(StackTraceElement[]::new));
            System.err.print("Exception in thread \"main\" ");
            cause.printStackTrace();
            System.exit(1);
        } catch (NoSuchMethodException e) {
            System.err.println("No main method found in class " + args[0]);
            System.exit(1);
        }
    }
}
