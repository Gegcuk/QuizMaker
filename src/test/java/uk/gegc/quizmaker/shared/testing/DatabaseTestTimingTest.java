package uk.gegc.quizmaker.shared.testing;

import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DatabaseTestTimingTest {
    @Test
    void examCostsKeepTheirOwnCountsInsideFixturesAndDropIncompleteWindows() {
        var millis = new AtomicLong();
        var timing = new DatabaseTestTiming(() -> millis.get() * 1_000_000);
        timing.beforeAll(null);
        timing.beforeEach(null);
        timing.measure(DatabaseTestTiming.ExamStep.BANK, () -> millis.addAndGet(99));
        timing.afterEach(null);
        timing.beforeEach(null);
        timing.beforeTestExecution(null);
        timing.prepare(() -> {
            timing.measure(DatabaseTestTiming.ExamStep.ANSWER, () -> millis.addAndGet(2));
            timing.measure(DatabaseTestTiming.ExamStep.NAVIGATION, () -> millis.addAndGet(3));
            return timing.measure(DatabaseTestTiming.ExamStep.ANSWER, () -> millis.addAndGet(4));
        });
        var failure = new IllegalStateException("private input");
        assertThatThrownBy(() -> timing.measure(DatabaseTestTiming.ExamStep.GRADING, () -> {
            millis.addAndGet(7);
            throw failure;
        })).isSameAs(failure);
        timing.afterTestExecution(null);
        timing.afterEach(null);
        assertThat(timing.summary(getClass())).endsWith(" 1 0 16 0 9");
        assertThat(timing.examSummary(getClass())).isEqualTo("[exam-steps] " + getClass().getName()
                + " 1 answer=2/6 navigation=1/3 grading=1/7");
        timing.beforeAll(null);
        assertThat(timing.examSummary(getClass())).endsWith(" 0");
    }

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
