package uk.gegc.quizmaker.features.quiz.application.generation;

/** A lexical scope for request, job and chunk threads. Never inherit it on pooled threads. */
public final class GenerationDiagnostics implements AutoCloseable {
    private static final ThreadLocal<GenerationDiagnostics> CURRENT = new ThreadLocal<>();
    private final GenerationDiagnostics previous = CURRENT.get();

    private GenerationDiagnostics() {
        CURRENT.set(this);
    }

    public static GenerationDiagnostics protect() {
        return new GenerationDiagnostics();
    }

    public static boolean active() {
        return CURRENT.get() != null;
    }

    @Override
    public void close() {
        if (previous == null) CURRENT.remove();
        else CURRENT.set(previous);
    }
}
