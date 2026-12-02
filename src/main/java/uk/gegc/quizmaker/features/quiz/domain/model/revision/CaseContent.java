package uk.gegc.quizmaker.features.quiz.domain.model.revision;

import java.nio.charset.StandardCharsets;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import static uk.gegc.quizmaker.features.quiz.domain.model.revision.CaseContentException.Reason.*;
import static uk.gegc.quizmaker.features.quiz.domain.model.revision.CaseContentException.require;

public final class CaseContent {
    public static final int VERSION = 1;
    public static final int TEXT_BYTES = 32 * 1024;
    public static final int REVISION_BYTES = 256 * 1024;
    public static final int RANGE_LIMIT = 16;
    public static final String SEPARATOR = "\n\n";

    private CaseContent() { }

    public enum Kind { DIRECT, DOCUMENT }

    public sealed interface Source permits Direct, Document {
        Kind kind();
        long minimumBytes();
    }

    public record Direct(String text) implements Source {
        public Direct { textBytes(text); }
        @Override public Kind kind() { return Kind.DIRECT; }
        @Override public long minimumBytes() { return textBytes(text); }
        @Override public String toString() { return "Direct[redacted]"; }
    }

    public record Range(int start, int end) { }

    public record Document(UUID documentId, long sourceVersion, List<Range> ranges) implements Source {
        public Document {
            require(documentId != null && sourceVersion >= 0 && ranges != null && !ranges.isEmpty(), INVALID_INPUT);
            require(ranges.size() <= RANGE_LIMIT, LIMIT_EXCEEDED);
            require(ranges.stream().allMatch(range -> range != null && range.start() >= 0
                    && range.end() > range.start()), INVALID_SELECTION);
            var sorted = ranges.stream().sorted(Comparator.comparingInt(Range::start)).toList();
            for (int i = 1; i < sorted.size(); i++) {
                require(sorted.get(i - 1).end() <= sorted.get(i).start(), INVALID_SELECTION);
            }
            require(rangeBytes(ranges) <= TEXT_BYTES, LIMIT_EXCEEDED);
            ranges = List.copyOf(ranges);
        }
        @Override public Kind kind() { return Kind.DOCUMENT; }
        @Override public long minimumBytes() { return rangeBytes(ranges); }
        @Override public String toString() { return "Document[redacted]"; }
    }

    /** Identities and revision values are assembled by the server's authoring application. */
    public record Command(QuizRevision revision, Map<UUID, Source> sourcesByCaseId) {
        public Command {
            require(revision != null && revision.schemaVersion() == 3 && sourcesByCaseId != null
                    && sourcesByCaseId.size() == revision.caseBlocks().size(), INVALID_INPUT);
            require(revision.caseBlocks().stream().map(RevisionCaseBlock::id)
                    .map(sourcesByCaseId::get).allMatch(Objects::nonNull), INVALID_INPUT);
            require(sourcesByCaseId.values().stream().mapToLong(Source::minimumBytes).sum() <= REVISION_BYTES,
                    LIMIT_EXCEEDED);
            sourcesByCaseId = Map.copyOf(sourcesByCaseId);
        }
        @Override public String toString() { return "CaseContent.Command[redacted]"; }
    }

    public record Receipt(UUID revisionId, boolean replayed) { }

    public record Binding(UUID caseId, UUID stimulusRevisionId) {
        public Binding {
            require(caseId != null && stimulusRevisionId != null, INVALID_INPUT);
        }
    }

    /** Server-resolved assembly context, never an authorization grant or a transport DTO. */
    public record ReadScope(UUID quizId, UUID revisionId, UUID ownerId) {
        public ReadScope {
            require(quizId != null && revisionId != null && ownerId != null, INVALID_INPUT);
        }
    }

    public record Snapshot(int version, String text) {
        @Override public String toString() { return "CaseContent.Snapshot[version=" + version + "]"; }
    }

    public static int textBytes(String text) {
        require(text != null, INVALID_INPUT);
        require(text.length() <= TEXT_BYTES, LIMIT_EXCEEDED);
        require(!text.isBlank() && text.codePoints().noneMatch(c -> c >= Character.MIN_SURROGATE
                && c <= Character.MAX_SURROGATE), INVALID_SELECTION);
        int bytes = text.getBytes(StandardCharsets.UTF_8).length;
        require(bytes <= TEXT_BYTES, LIMIT_EXCEEDED);
        return bytes;
    }

    private static long rangeBytes(List<Range> ranges) {
        return ranges.stream().mapToLong(range -> (long) range.end() - range.start()).sum()
                + (long) (ranges.size() - 1) * SEPARATOR.length();
    }
}
