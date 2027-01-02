package uk.gegc.quizmaker.features.attempt.domain.model.selection;

import uk.gegc.quizmaker.features.question.domain.model.DifficultyLevel;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.AdaptiveStrategyConfig;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.QuizRevision;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import static uk.gegc.quizmaker.features.attempt.domain.model.selection.QuestionSelectionException.Reason.*;
import static uk.gegc.quizmaker.features.attempt.domain.model.selection.QuestionSelectionException.require;

/**
 * Internal decisions over trusted, immutable facts. The caller verifies access, the exact form
 * binding and eligibility, and derives correctness from accepted responses. No content or keys.
 */
public interface AdaptiveStrategy {
    int VERSION = 1; // Evidence format, independent of the published strategy version.

    Decision decide(Input input);

    record Reference(UUID attemptId, UUID quizRevisionId, UUID configurationId) {
        public Reference {
            require(attemptId != null && quizRevisionId != null && configurationId != null, INVALID_INPUT);
        }
        @Override public String toString() { return "AdaptiveReference[redacted]"; }
    }

    /** sourceItemId identifies the revision occurrence for a later progressive append. */
    record Candidate(UUID sourceItemId, int authoredPosition, UUID questionId, UUID questionRevisionId,
                     DifficultyLevel difficulty, Set<UUID> topicIds) {
        public Candidate {
            require(sourceItemId != null && authoredPosition >= 0 && questionId != null && questionRevisionId != null
                    && topicIds != null && topicIds.stream().noneMatch(Objects::isNull), INVALID_ITEM);
            topicIds = Set.copyOf(topicIds);
        }
        @Override public String toString() { return "AdaptiveCandidate[redacted]"; }
    }

    /** Complete flat revision metadata, including excluded and previously selected questions. */
    record Bank(UUID quizRevisionId, int revisionSchemaVersion, List<Candidate> candidates) {
        public Bank {
            require(revisionSchemaVersion == 1, UNSUPPORTED_REVISION_VERSION);
            require(quizRevisionId != null && candidates != null, INVALID_INPUT);
            var items = new HashSet<UUID>();
            var questions = new HashSet<UUID>();
            var revisions = new HashSet<UUID>();
            var positions = new HashSet<Integer>();
            for (Candidate candidate : candidates) {
                require(candidate != null, INVALID_ITEM);
                require(items.add(candidate.sourceItemId()) && questions.add(candidate.questionId())
                        && revisions.add(candidate.questionRevisionId()), DUPLICATE_ITEM);
                require(positions.add(candidate.authoredPosition()), DUPLICATE_POSITION);
            }
            candidates = candidates.stream().sorted(Comparator.comparingInt(Candidate::authoredPosition)).toList();
        }

        public static Bank fromRevision(QuizRevision revision) {
            require(revision != null, INVALID_INPUT);
            require(revision.flat(), UNSUPPORTED_REVISION_VERSION);
            // QuizRevision guarantees authored order and identical metadata for repeated occurrences.
            // Collapse only those occurrences. Two revisions of one source remain an invalid bank.
            var seen = new HashSet<UUID>();
            var candidates = new ArrayList<Candidate>();
            for (var item : revision.items()) {
                var question = item.question();
                if (seen.add(question.id())) {
                    candidates.add(new Candidate(item.id(), item.authoredPosition(), question.questionId(),
                            question.id(), question.difficultyLevel(), question.topicIds()));
                }
            }
            return new Bank(revision.id(), revision.schemaVersion(), candidates);
        }

        @Override public String toString() { return "AdaptiveBank[redacted]"; }
    }

    /** Zero-based path position, independent of the item's authored position. */
    record Accepted(UUID attemptId, UUID responseId, UUID sourceItemId, int position, Boolean correct) {
        public Accepted {
            require(attemptId != null && responseId != null && sourceItemId != null && position >= 0
                    && correct != null, INVALID_INPUT);
        }
        @Override public String toString() { return "AdaptiveAccepted[redacted]"; }
    }

    /** The captured exclusion set is required even when empty. A failed lookup cannot mean exhaustion. */
    record Input(int version, Reference reference, AdaptiveStrategyConfig configuration, Bank bank,
                 Set<UUID> excludedAtStart, List<Accepted> accepted) {
        public Input {
            require(version == VERSION, UNSUPPORTED_VERSION);
            require(reference != null && configuration != null && bank != null
                    && excludedAtStart != null && accepted != null, INVALID_INPUT);
            require(reference.quizRevisionId().equals(bank.quizRevisionId()), REVISION_MISMATCH);
            require(excludedAtStart.stream().noneMatch(Objects::isNull)
                    && accepted.stream().noneMatch(Objects::isNull), INVALID_INPUT);
            excludedAtStart = Set.copyOf(excludedAtStart);
            accepted = List.copyOf(accepted);
        }
        @Override public String toString() { return "AdaptiveInput[version=" + version + "]"; }
    }

    /** Protected provenance only. The decision writer owns durable evidence and command replay. */
    record Evidence(int version, int strategyVersion, Reference reference, String configurationFingerprint,
                    List<UUID> acceptedResponseIds) {
        public Evidence {
            require(version == VERSION && strategyVersion > 0 && reference != null
                    && configurationFingerprint != null && configurationFingerprint.matches("[0-9a-f]{64}")
                    && acceptedResponseIds != null && acceptedResponseIds.stream().noneMatch(Objects::isNull)
                    && new HashSet<>(acceptedResponseIds).size() == acceptedResponseIds.size(), INVALID_RESULT);
            acceptedResponseIds = List.copyOf(acceptedResponseIds);
        }
        @Override public String toString() { return "AdaptiveEvidence[redacted]"; }
    }

    enum SelectionReason { FIRST, AFTER_CORRECT, AFTER_INCORRECT }
    enum StopReason { MASTERY, ITEM_LIMIT, SCORE_THRESHOLD }

    sealed interface Decision permits Selected, Stopped, NoEligibleItem {
        Evidence evidence();
    }

    record Selected(Evidence evidence, UUID sourceItemId, SelectionReason reason,
                    int requestedGrade, int selectedGrade) implements Decision {
        public Selected {
            require(evidence != null && sourceItemId != null && reason != null && requestedGrade >= 1
                    && requestedGrade <= 5 && selectedGrade >= 1 && selectedGrade <= 5, INVALID_RESULT);
        }
        @Override public String toString() { return "AdaptiveSelected[redacted]"; }
    }

    record Stopped(Evidence evidence, StopReason reason) implements Decision {
        public Stopped { require(evidence != null && reason != null, INVALID_RESULT); }
        @Override public String toString() { return "AdaptiveStopped[redacted]"; }
    }

    /** Block advancement. Only the lifecycle owner can establish irrecoverability and cancel. */
    record NoEligibleItem(Evidence evidence) implements Decision {
        public NoEligibleItem { require(evidence != null, INVALID_RESULT); }
        @Override public String toString() { return "AdaptiveNoEligibleItem[redacted]"; }
    }
}
