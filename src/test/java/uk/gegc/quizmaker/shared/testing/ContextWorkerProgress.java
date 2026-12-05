package uk.gegc.quizmaker.shared.testing;

import org.junit.jupiter.api.extension.ExtensionContext;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/** One bounded, atomically replaced progress record per isolated test worker. */
final class ContextWorkerProgress {
    private static final String DIRECTORY = System.getProperty("quizmaker.tests.progress.directory", "");
    private static final String FORK = System.getProperty("quizmaker.tests.context-fork", "");
    private static final boolean ENABLED = !DIRECTORY.isEmpty() && FORK.matches("[1-4]");
    private static final String LANE = Boolean.getBoolean("quizmaker.tests.exclusive-context")
            ? "context-exclusive" : "context";
    private static long sequence;
    private static int completed;

    private ContextWorkerProgress() {}

    static void mark(ExtensionContext context, String phase) {
        if (!ENABLED) return;
        var type = context.getRequiredTestClass();
        boolean topLevelComplete = phase.equals("finished") && type.getEnclosingClass() == null;
        record(type, context.getTestMethod().map(method -> method.getName()).orElse("-"), phase, topLevelComplete);
    }

    static void contextClose(Class<?> type, String phase) {
        if (ENABLED) record(type, "-", phase, false);
    }

    private static synchronized void record(Class<?> type, String method, String phase, boolean topLevelComplete) {
        if (topLevelComplete) completed++;
        try {
            var directory = Path.of(DIRECTORY);
            Files.createDirectories(directory);
            var state = directory.resolve(LANE + "-" + FORK + ".state");
            var pending = directory.resolve(state.getFileName() + ".tmp");
            Files.writeString(pending, String.join("\t",
                    Long.toString(ProcessHandle.current().pid()), Long.toString(++sequence),
                    Integer.toString(completed), type.getName(), method, phase) + "\n");
            Files.move(pending, state, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException | RuntimeException ignored) {
            // Progress evidence cannot change the test result.
        }
    }
}
