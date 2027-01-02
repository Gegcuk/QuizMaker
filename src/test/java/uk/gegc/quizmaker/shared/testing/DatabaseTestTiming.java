package uk.gegc.quizmaker.shared.testing;

import org.junit.jupiter.api.extension.AfterAllCallback;
import org.junit.jupiter.api.extension.AfterEachCallback;
import org.junit.jupiter.api.extension.AfterTestExecutionCallback;
import org.junit.jupiter.api.extension.BeforeAllCallback;
import org.junit.jupiter.api.extension.BeforeEachCallback;
import org.junit.jupiter.api.extension.BeforeTestExecutionCallback;
import org.junit.jupiter.api.extension.ExtensionContext;

import java.util.EnumMap;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/** Register once per sequential database suite. Reports only complete invocation windows. */
public final class DatabaseTestTiming implements BeforeAllCallback, BeforeEachCallback,
        BeforeTestExecutionCallback, AfterTestExecutionCallback, AfterEachCallback, AfterAllCallback {
    public enum ExamStep { BANK, ANSWER, NAVIGATION, SUBMISSION, GRADING, CAPTURE, RESTORE }

    private static final class Measurement {
        int calls;
        long nanos;
    }

    private final EnumMap<ExamStep, Measurement> invocation = new EnumMap<>(ExamStep.class);
    private final EnumMap<ExamStep, Measurement> totals = new EnumMap<>(ExamStep.class);
    private final LongSupplier clock;
    private int completed;
    private long setup, body, cleanup, fixtures;
    private long started, entered, exited, preparation;
    private boolean bodyFinished, preparing;

    public DatabaseTestTiming() {
        this(System::nanoTime);
    }

    DatabaseTestTiming(LongSupplier clock) {
        this.clock = clock;
    }

    @Override public void beforeAll(ExtensionContext context) {
        totals.clear();
        completed = 0;
        setup = body = cleanup = fixtures = 0;
    }

    @Override public void beforeEach(ExtensionContext context) {
        invocation.clear();
        bodyFinished = false;
        preparation = 0;
        started = clock.getAsLong();
    }

    @Override public void beforeTestExecution(ExtensionContext context) {
        entered = clock.getAsLong();
    }

    /** Measure fixture work inside the test body, counting nested builders only once. */
    public <T> T prepare(Supplier<T> builder) {
        if (preparing) return builder.get();
        preparing = true;
        long before = clock.getAsLong();
        try {
            return builder.get();
        } finally {
            preparing = false;
            preparation += clock.getAsLong() - before;
        }
    }

    /** Leaf operations may lie within prepare(). They do not change the enclosing fixture total. */
    public <T> T measure(ExamStep step, Supplier<T> operation) {
        var sample = invocation.computeIfAbsent(step, ignored -> new Measurement());
        long before = clock.getAsLong();
        try {
            return operation.get();
        } finally {
            sample.nanos += clock.getAsLong() - before;
            sample.calls++;
        }
    }

    @Override public void afterTestExecution(ExtensionContext context) {
        exited = clock.getAsLong();
        bodyFinished = true;
    }

    @Override public void afterEach(ExtensionContext context) {
        if (!bodyFinished) return;
        setup += entered - started;
        body += exited - entered;
        cleanup += clock.getAsLong() - exited;
        fixtures += preparation;
        invocation.forEach((step, sample) -> {
            var total = totals.computeIfAbsent(step, ignored -> new Measurement());
            total.calls += sample.calls;
            total.nanos += sample.nanos;
        });
        completed++;
    }

    @Override public void afterAll(ExtensionContext context) {
        System.out.println(summary(context.getRequiredTestClass()));
        if (!totals.isEmpty()) System.out.println(examSummary(context.getRequiredTestClass()));
    }

    String examSummary(Class<?> suite) {
        var line = new StringBuilder("[exam-steps] ").append(suite.getName()).append(' ').append(completed);
        totals.forEach((step, total) -> line.append(' ').append(step.name().toLowerCase(Locale.ROOT))
                .append('=').append(total.calls).append('/').append(millis(total.nanos)));
        return line.toString();
    }

    String summary(Class<?> suite) {
        return "[test-phases] " + suite.getName() + " " + completed + " " + millis(setup) + " "
                + millis(body) + " " + millis(cleanup) + " " + millis(fixtures);
    }

    private static long millis(long nanos) {
        return TimeUnit.NANOSECONDS.toMillis(nanos);
    }
}
