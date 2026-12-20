package uk.gegc.quizmaker.features.attempt.application;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import uk.gegc.quizmaker.features.attempt.audit.domain.ExecutionAudit.Purpose;

/** Installation-owned authority. Resolve current scoped grants without remote I/O and protect them through commit. */
public interface ScenarioInspectionAuthority {
    String HISTORY_PERMISSION = "ATTEMPT_BRANCH_HISTORY_READ";

    /** Check installation and quiz scope. A scoped operator grant can supply graph rights independently of authorship. */
    Optional<Grant> graph(UUID actor, UUID quiz, UUID revision);

    /** Independently check HISTORY_PERMISSION, current assignment/organization scope and the bound learner. */
    Optional<Grant> history(UUID actor, UUID quiz, UUID revision, UUID assignment, UUID publication,
                            UUID organization, UUID learner, UUID attempt);

    record Grant(UUID installation, UUID organization, Purpose purpose, Instant auditRetainedUntil,
                 boolean operatorGraphAccess) {
        @Override public String toString() { return "ScenarioInspectionGrant[redacted]"; }
    }
}
