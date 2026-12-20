package uk.gegc.quizmaker.features.quiz.application;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Authorized publication and exact immutable settings for authorized launch owners. */
public interface CompletionActivityPublicationService {
    int VERSION = 1;

    record Command(int policyVersion, UUID commandId, UUID quizRevisionId, long quizPublicationVersion,
                   long expectedActivityVersion, List<UUID> requiredQuestionRevisionIds) {
        @Override public String toString() { return "CompletionActivityPublishCommand[redacted]"; }
    }

    record Requirement(UUID questionRevisionId, UUID sourceItemId) { }

    record Publication(UUID id, UUID quizId, UUID quizRevisionId, long quizPublicationVersion, long activityVersion,
                       int policyVersion, int noticeVersion, int questionCount, List<Requirement> requirements) {
        public Publication { requirements = List.copyOf(requirements); }
        public List<UUID> requiredQuestionRevisionIds() {
            return requirements.stream().map(Requirement::questionRevisionId).toList();
        }
    }

    record Published(Publication publication, boolean replayed) { }

    Published publish(UUID quizId, Command command);

    /** These reads require an already authorized, locked quiz in the caller's transaction. */
    Optional<Publication> read(UUID quizId, UUID publicationId);
    /** Validates and locks the exact activity after the caller has verified assignment source authority. */
    boolean validAssignmentSource(UUID publicationId, UUID revisionId);
    long currentVersion(UUID quizId);
}
