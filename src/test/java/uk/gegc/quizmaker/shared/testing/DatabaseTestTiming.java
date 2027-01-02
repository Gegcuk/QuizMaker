package uk.gegc.quizmaker.shared.testing;

import org.junit.jupiter.api.extension.AfterAllCallback;
import org.junit.jupiter.api.extension.AfterEachCallback;
import org.junit.jupiter.api.extension.AfterTestExecutionCallback;
import org.junit.jupiter.api.extension.BeforeAllCallback;
import org.junit.jupiter.api.extension.BeforeEachCallback;
import org.junit.jupiter.api.extension.BeforeTestExecutionCallback;
import org.junit.jupiter.api.extension.ExtensionContext;

import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/** Register once per sequential database suite. Reports only complete invocation windows. */
public final class DatabaseTestTiming implements BeforeAllCallback, BeforeEachCallback,
        BeforeTestExecutionCallback, AfterTestExecutionCallback, AfterEachCallback, AfterAllCallback {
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
        completed = 0;
        setup = body = cleanup = fixtures = 0;
    }

    @Override public void beforeEach(ExtensionContext context) {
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
        completed++;
    }

    @Override public void afterAll(ExtensionContext context) {
        System.out.println(summary(context.getRequiredTestClass()));
    }

    String summary(Class<?> suite) {
        return "[test-phases] " + suite.getName() + " " + completed + " " + millis(setup) + " "
                + millis(body) + " " + millis(cleanup) + " " + millis(fixtures);
    }

    private static long millis(long nanos) {
        return TimeUnit.NANOSECONDS.toMillis(nanos);
    }
}
