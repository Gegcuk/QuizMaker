package uk.gegc.quizmaker.shared.testing;

import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DatabaseTestTimingTest {
    @Test
    void recordsCompletedWindowsAndPreservesTheOriginalFailure() {
        var millis = new AtomicLong();
        var timing = new DatabaseTestTiming(() -> millis.get() * 1_000_000);
        timing.beforeAll(null);
        timing.beforeEach(null);
        millis.set(10);
        timing.beforeTestExecution(null);
        var failure = new IllegalStateException("private input");
        assertThatThrownBy(() -> timing.prepare(() -> {
            timing.prepare(() -> millis.addAndGet(20));
            throw failure;
        })).isSameAs(failure);
        millis.addAndGet(30);
        timing.afterTestExecution(null);
        millis.addAndGet(40);
        timing.afterEach(null);
        timing.beforeEach(null);
        millis.addAndGet(50);
        timing.afterEach(null); // Setup failed before entering the method.
        assertThat(timing.summary(getClass())).isEqualTo("[test-phases] " + getClass().getName() + " 1 10 50 40 20");
        timing.beforeAll(null);
        assertThat(timing.summary(getClass())).endsWith(" 0 0 0 0 0");
    }
}
