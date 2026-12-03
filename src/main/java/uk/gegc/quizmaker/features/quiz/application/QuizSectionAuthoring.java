package uk.gegc.quizmaker.features.quiz.application;

import uk.gegc.quizmaker.features.quiz.domain.model.revision.CaseContent.Snapshot;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.CaseContent.Source;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.RevisionStructure;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import static uk.gegc.quizmaker.features.quiz.domain.model.revision.CaseContent.REVISION_BYTES;
import static uk.gegc.quizmaker.features.quiz.domain.model.revision.CaseContentException.Reason.*;
import static uk.gegc.quizmaker.features.quiz.domain.model.revision.CaseContentException.require;

/** Author-facing commands and reads. All identities except the requested quiz and revision keys are resolved server-side. */
public interface QuizSectionAuthoring {
    Published publish(Publication command);

    AuthorRevision read(UUID quizId, UUID revisionId);

    record Publication(UUID quizId, UUID revisionId, UUID baseRevisionId, List<Section> sections) {
        public Publication {
            require(quizId != null && revisionId != null && baseRevisionId != null
                    && !revisionId.equals(baseRevisionId) && sections != null && !sections.isEmpty()
                    && sections.stream().allMatch(Objects::nonNull), INVALID_INPUT);
            sections = List.copyOf(sections);
            var questions = new HashSet<UUID>();
            long minimumBytes = 0;
            for (var section : sections) {
                for (var item : section.questionRevisionIds()) require(questions.add(item), INVALID_STRUCTURE);
                for (var block : section.cases()) {
                    minimumBytes += block.source().minimumBytes();
                    require(minimumBytes <= REVISION_BYTES, LIMIT_EXCEEDED);
                }
            }
        }

        public int revisionSchemaVersion() {
            return sections.stream().allMatch(section -> section.cases().isEmpty()) ? 2 : 3;
        }

        @Override public String toString() { return "StructuredPublication[redacted]"; }
    }

    record Section(String title, String instructions, List<UUID> questionRevisionIds, List<Case> cases) {
        public Section {
            require(title != null && !title.isBlank() && title.length() <= 100 && validUnicode(title)
                    && (instructions == null || (instructions.length() <= 1_000 && validUnicode(instructions)))
                    && questionRevisionIds != null && !questionRevisionIds.isEmpty()
                    && questionRevisionIds.stream().allMatch(Objects::nonNull)
                    && cases != null && cases.stream().allMatch(Objects::nonNull), INVALID_INPUT);
            questionRevisionIds = List.copyOf(questionRevisionIds);
            cases = List.copyOf(cases);
            var members = new HashSet<>(questionRevisionIds);
            require(members.size() == questionRevisionIds.size(), INVALID_STRUCTURE);
            var claimed = new HashSet<UUID>();
            for (var block : cases) {
                for (var item : block.questionRevisionIds()) {
                    require(members.contains(item) && claimed.add(item), INVALID_STRUCTURE);
                }
            }
        }

        @Override public String toString() { return "AuthorSection[redacted]"; }
    }

    private static boolean validUnicode(String text) {
        return text.codePoints().noneMatch(point -> point >= Character.MIN_SURROGATE && point <= Character.MAX_SURROGATE);
    }

    record Case(List<UUID> questionRevisionIds, boolean atomic, Source source) {
        public Case {
            require(questionRevisionIds != null && !questionRevisionIds.isEmpty() && source != null
                    && questionRevisionIds.stream().allMatch(Objects::nonNull), INVALID_INPUT);
            questionRevisionIds = List.copyOf(questionRevisionIds);
        }
    }

    record Published(UUID quizId, UUID revisionId, int revisionSchemaVersion) { }

    record AuthorRevision(UUID quizId, int revisionSchemaVersion, RevisionStructure structure,
                          Map<UUID, UUID> questionRevisions, Map<UUID, Snapshot> passages) {
        public AuthorRevision {
            questionRevisions = Map.copyOf(questionRevisions);
            passages = Map.copyOf(passages);
        }

        @Override public String toString() { return "AuthorRevision[redacted]"; }
    }
}
