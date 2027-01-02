package uk.gegc.quizmaker.features.attempt.start;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.TestInstance;
import org.springframework.security.core.context.SecurityContextHolder;
import uk.gegc.quizmaker.shared.testing.DatabaseTestTiming.ExamStep;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

/** One disposable catalog per sequential suite. Only synthetic, committed preconditions are reusable. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
abstract class PreparedExamFixture extends AttemptStartFixture {
    private int nextSlot;
    private Map<String, String> columns;

    private ExamRows capture() {
        // Only the seed tables vary. The source tables stay fixed throughout this suite's catalog lifetime.
        if (columns == null) columns = ExamRows.insertableColumns(sql);
        return new ExamRows(sql, nextSlot++, columns);
    }

    // Each instance binds one immutable scenario to one builder. No dependence on method order.
    final class Prepared<T> {
        private final Supplier<T> build;
        private ExamRows rows;
        private T value;
        private String author, actor;
        private UUID owner, quiz;
        private Instant time;

        Prepared(Supplier<T> build) {
            this.build = build;
        }

        T get() {
            return phases.prepare(() -> {
                if (rows == null) {
                    createOwnerAndQuiz();
                    value = build.get();
                    author = username;
                    owner = ownerId;
                    quiz = quizId;
                    time = clock.instant();
                    var authentication = SecurityContextHolder.getContext().getAuthentication();
                    actor = authentication == null ? null : authentication.getName();
                    // Publish the snapshot only after the entire capture succeeds.
                    rows = phases.measure(ExamStep.CAPTURE, PreparedExamFixture.this::capture);
                } else {
                    restoreRows();
                    username = author;
                    ownerId = owner;
                    quizId = quiz;
                    clock.at(time);
                    SecurityContextHolder.clearContext();
                    if (actor != null) authenticate(actor);
                }
                return value;
            });
        }

        void restoreRows() {
            phases.measure(ExamStep.RESTORE, () -> {
                rows.restore(sql, tx);
                return null;
            });
        }
    }

    @AfterEach void clearAuditEvidence() {
        if (count("execution_audit_fact") > 0) {
            truncateFixtureTables("execution_audit_delivery", "execution_audit_fact");
        }
    }
}
