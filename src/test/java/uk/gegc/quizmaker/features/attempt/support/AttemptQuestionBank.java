package uk.gegc.quizmaker.features.attempt.support;

import com.fasterxml.jackson.databind.node.ObjectNode;
import uk.gegc.quizmaker.features.question.application.QuestionContracts;
import uk.gegc.quizmaker.features.question.domain.model.Difficulty;
import uk.gegc.quizmaker.features.question.domain.model.DifficultyLevel;
import uk.gegc.quizmaker.features.question.domain.model.Question;
import uk.gegc.quizmaker.features.question.domain.model.QuestionType;
import uk.gegc.quizmaker.features.question.domain.repository.QuestionRepository;
import uk.gegc.quizmaker.features.quiz.domain.model.Quiz;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.IntFunction;
import java.util.stream.IntStream;

/** Create one ordered bank in the caller's fixture transaction. Publication still uses the real writer. */
public record AttemptQuestionBank(QuestionRepository questions, Quiz quiz, UUID ownerId) {
    public List<UUID> save(List<QuestionType> types, String explanation) {
        return save(types, explanation, index -> null);
    }

    public List<UUID> save(List<QuestionType> types, String explanation, IntFunction<Integer> grades) {
        var drafts = IntStream.range(0, types.size())
                .mapToObj(i -> draft(types.get(i), explanation, grades.apply(i))).toList();
        return questions.saveAllAndFlush(drafts).stream().map(Question::getId).toList();
    }

    private Question draft(QuestionType type, String explanation, Integer grade) {
        var question = new Question();
        question.setType(type);
        question.setDifficulty(Difficulty.EASY);
        question.setQuestionText("Frozen " + type);
        if (grade != null) question.recordDifficulty(new DifficultyLevel(DifficultyLevel.V1, grade));
        var content = (ObjectNode) QuestionContracts.example(type, QuestionContracts.View.AUTHOR);
        if (type == QuestionType.FILL_GAP) {
            content.putArray("options").add("Paris").add("Rome").add("London").add("Berlin")
                    .add("Madrid").add("Lisbon").add("Vienna");
        }
        question.setContent(content.toString());
        if (explanation != null) question.setExplanation(explanation);
        question.establishSourceOwner(ownerId);
        question.setQuizId(new ArrayList<>(List.of(quiz)));
        return question;
    }
}
