package uk.gegc.quizmaker.features.question.infra.mapping;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import uk.gegc.quizmaker.features.question.api.dto.CreateQuestionRequest;
import uk.gegc.quizmaker.features.question.api.dto.QuestionContentAvailability;
import uk.gegc.quizmaker.features.question.api.dto.UpdateQuestionRequest;
import uk.gegc.quizmaker.features.question.domain.model.Difficulty;
import uk.gegc.quizmaker.features.question.domain.model.Question;
import uk.gegc.quizmaker.features.question.domain.model.QuestionType;
import uk.gegc.quizmaker.features.quiz.domain.model.Quiz;
import uk.gegc.quizmaker.features.tag.domain.model.Tag;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class QuestionMapperTest {

    private final ObjectMapper json = new ObjectMapper();

    @Test
    void toEntity_mapsAuthoringFieldsAndResolvedAssociations() throws Exception {
        var request = json.readValue("""
                {
                  "type": "TRUE_FALSE",
                  "difficulty": "EASY",
                  "questionText": "Eye protection is required in the workshop.",
                  "content": {"answer": true},
                  "hint": "Check the posted workshop rules.",
                  "explanation": "Safety glasses reduce the risk of eye injuries.",
                  "attachmentUrl": "https://example.com/workshop-rules.png",
                  "attachmentAssetId": "e996a638-062b-46fb-8f52-3de29d66e649"
                }
                """, CreateQuestionRequest.class);
        Quiz induction = newQuiz();
        Quiz refresher = newQuiz();
        Tag safety = newTag("Safety");
        Tag workshop = newTag("Workshop");
        request.setQuizIds(List.of(induction.getId(), refresher.getId()));
        request.setTagIds(List.of(safety.getId(), workshop.getId()));

        Question question = QuestionMapper.toEntity(request, List.of(induction, refresher), List.of(safety, workshop));

        assertThat(question.getType()).isEqualTo(QuestionType.TRUE_FALSE);
        assertThat(question.getDifficulty()).isEqualTo(Difficulty.EASY);
        assertThat(question.getQuestionText()).isEqualTo(request.getQuestionText());
        assertThat(json.readTree(question.getContent())).isEqualTo(request.getContent());
        assertThat(question.getHint()).isEqualTo(request.getHint());
        assertThat(question.getExplanation()).isEqualTo(request.getExplanation());
        assertThat(question.getAttachmentUrl()).isEqualTo(request.getAttachmentUrl());
        assertThat(question.getAttachmentAssetId()).isEqualTo(request.getAttachmentAssetId());
        assertThat(question.getQuizId()).containsExactly(induction, refresher);
        assertThat(question.getTags()).containsExactly(safety, workshop);
    }

    @Test
    void toDto_mapsStoredContentAndExactAssociationIds() {
        Question question = storedQuestion();
        Quiz induction = newQuiz();
        Quiz refresher = newQuiz();
        Tag safety = newTag("Safety");
        Tag workshop = newTag("Workshop");
        question.getQuizId().addAll(List.of(induction, refresher));
        question.getTags().addAll(List.of(safety, workshop));
        question.setCreatedAt(Instant.parse("2025-05-19T10:00:00Z"));
        question.setUpdatedAt(Instant.parse("2025-05-19T11:30:00Z"));

        var dto = QuestionMapper.toDto(question);

        assertThat(dto.getId()).isEqualTo(question.getId());
        assertThat(dto.getType()).isEqualTo(QuestionType.TRUE_FALSE);
        assertThat(dto.getDifficulty()).isEqualTo(Difficulty.EASY);
        assertThat(dto.getQuestionText()).isEqualTo(question.getQuestionText());
        assertThat(dto.getContentAvailability()).isEqualTo(QuestionContentAvailability.AVAILABLE);
        assertThat(dto.getContent()).isEqualTo(json.createObjectNode().put("answer", true));
        assertThat(dto.getHint()).isEqualTo(question.getHint());
        assertThat(dto.getExplanation()).isEqualTo(question.getExplanation());
        assertThat(dto.getAttachmentUrl()).isEqualTo(question.getAttachmentUrl());
        assertThat(dto.getQuizIds()).containsExactlyInAnyOrder(induction.getId(), refresher.getId());
        assertThat(dto.getTagIds()).containsExactlyInAnyOrder(safety.getId(), workshop.getId());
        assertThat(dto.getCreatedAt()).isEqualTo(question.getCreatedAt());
        assertThat(dto.getUpdatedAt()).isEqualTo(question.getUpdatedAt());
    }

    @Test
    void updateEntity_changesSuppliedFieldsAndPreservesOmittedValues() throws Exception {
        Question question = storedQuestion();
        Quiz induction = newQuiz();
        Quiz refresher = newQuiz();
        Tag safety = newTag("Safety");
        UUID originalAttachment = question.getAttachmentAssetId();
        question.getQuizId().add(induction);
        question.getTags().add(safety);
        var request = json.readValue("""
                {
                  "type": "MCQ_SINGLE",
                  "difficulty": "MEDIUM",
                  "questionText": "Which eyewear should you wear in the workshop?",
                  "content": {
                    "options": [
                      {"id": "safety", "text": "Rated safety glasses", "correct": true},
                      {"id": "prescription", "text": "Ordinary prescription glasses", "correct": false},
                      {"id": "sun", "text": "Sunglasses", "correct": false},
                      {"id": "none", "text": "No eyewear", "correct": false}
                    ]
                  },
                  "explanation": "Use safety glasses rated for the task."
                }
                """, UpdateQuestionRequest.class);
        request.setQuizIds(List.of(refresher.getId()));

        QuestionMapper.updateEntity(question, request, List.of(refresher), null);

        assertThat(question.getType()).isEqualTo(QuestionType.MCQ_SINGLE);
        assertThat(question.getDifficulty()).isEqualTo(Difficulty.MEDIUM);
        assertThat(question.getQuestionText()).isEqualTo(request.getQuestionText());
        var dto = QuestionMapper.toDto(question);
        assertThat(dto.getContentAvailability()).isEqualTo(QuestionContentAvailability.AVAILABLE);
        assertThat(dto.getContent()).isEqualTo(request.getContent());
        assertThat(question.getExplanation()).isEqualTo(request.getExplanation());
        assertThat(question.getHint()).isEqualTo("Check the posted workshop rules.");
        assertThat(question.getAttachmentUrl()).isEqualTo("https://example.com/workshop-rules.png");
        assertThat(question.getAttachmentAssetId()).isEqualTo(originalAttachment);
        assertThat(question.getQuizId()).containsExactly(refresher);
        assertThat(question.getTags()).containsExactly(safety);
    }

    private static Question storedQuestion() {
        var question = new Question();
        question.setId(UUID.randomUUID());
        question.setType(QuestionType.TRUE_FALSE);
        question.setDifficulty(Difficulty.EASY);
        question.setQuestionText("Eye protection is required in the workshop.");
        question.setContent("{\"answer\":true}");
        question.setHint("Check the posted workshop rules.");
        question.setExplanation("Safety glasses reduce the risk of eye injuries.");
        question.setAttachmentUrl("https://example.com/workshop-rules.png");
        question.setAttachmentAssetId(UUID.randomUUID());
        return question;
    }

    private static Quiz newQuiz() {
        var quiz = new Quiz();
        quiz.setId(UUID.randomUUID());
        return quiz;
    }

    private static Tag newTag(String name) {
        return new Tag(UUID.randomUUID(), name, null);
    }
}
