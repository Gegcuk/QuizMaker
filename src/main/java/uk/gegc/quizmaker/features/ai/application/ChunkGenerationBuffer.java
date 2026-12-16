package uk.gegc.quizmaker.features.ai.application;

import uk.gegc.quizmaker.features.question.domain.model.Question;
import uk.gegc.quizmaker.features.question.domain.model.QuestionType;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;

/** Selects one validated attempt per type for both normal completion and deadline recovery. */
public final class ChunkGenerationBuffer {
    private static final ThreadLocal<ChunkGenerationBuffer> SUBMISSION = new ThreadLocal<>();
    private final Map<QuestionType, List<Question>> candidates = new EnumMap<>(QuestionType.class);
    private final Set<GeneratedQuestionSemanticIdentity.Identity> alreadyAccepted;
    private boolean frozen;
    private List<Question> completed;

    public ChunkGenerationBuffer() {
        this(Set.of());
    }

    /** Redistribution updates the job's accepted set only after freezing this buffer. */
    public ChunkGenerationBuffer(Set<GeneratedQuestionSemanticIdentity.Identity> alreadyAccepted) {
        this.alreadyAccepted = alreadyAccepted;
    }

    public static ChunkGenerationBuffer currentSubmission() {
        return SUBMISSION.get();
    }

    public <T> T submit(Supplier<T> action) {
        ChunkGenerationBuffer previous = SUBMISSION.get();
        SUBMISSION.set(this);
        try {
            return action.get();
        } finally {
            if (previous == null) SUBMISSION.remove(); else SUBMISSION.set(previous);
        }
    }

    public synchronized void record(QuestionType type, List<Question> questions) {
        if (frozen || questions.isEmpty() || ProviderDeadline.isExpired()) return;
        // Compare only competing attempts. Retain the first on ties and keep the original
        // order and duplicates for final coverage accounting.
        List<Question> previous = candidates.get(type);
        if (previous == null || distinctCount(questions) > distinctCount(previous)) {
            candidates.put(type, List.copyOf(questions));
        }
    }

    private long distinctCount(List<Question> questions) {
        return questions.stream()
                .map(GeneratedQuestionSemanticIdentity::from)
                .flatMap(Optional::stream)
                .filter(identity -> !alreadyAccepted.contains(identity))
                .distinct()
                .count();
    }

    public synchronized List<Question> bestFor(QuestionType type) {
        return candidates.getOrDefault(type, List.of());
    }

    public synchronized void complete(List<Question> questions) {
        if (!frozen && !ProviderDeadline.isExpired()) completed = List.copyOf(questions);
    }

    public synchronized List<Question> freeze() {
        frozen = true;
        if (completed != null) return new ArrayList<>(completed);
        List<Question> result = new ArrayList<>();
        candidates.values().forEach(result::addAll);
        return result;
    }
}
