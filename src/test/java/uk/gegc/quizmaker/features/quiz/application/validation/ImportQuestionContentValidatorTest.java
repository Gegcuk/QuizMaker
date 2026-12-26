package uk.gegc.quizmaker.features.quiz.application.validation;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import uk.gegc.quizmaker.features.ai.infra.schema.QuestionSchemaRegistry;
import uk.gegc.quizmaker.features.question.application.QuestionContractException;
import uk.gegc.quizmaker.features.question.application.QuestionContracts;
import uk.gegc.quizmaker.features.question.domain.model.QuestionType;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ImportQuestionContentValidatorTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private final ImportQuestionContentValidator validator =
            new ImportQuestionContentValidator(new QuestionSchemaRegistry(mapper));

    @ParameterizedTest
    @EnumSource(value = QuestionType.class, names = "HOTSPOT", mode = EnumSource.Mode.EXCLUDE)
    void acceptsThePublishedAuthorExampleForEachImportableFamily(QuestionType type) {
        var example = QuestionContracts.example(type, QuestionContracts.View.AUTHOR);
        assertThatCode(() -> validator.validate(type, example)).doesNotThrowAnyException();
    }

    @Test
    void usesEditableOptionCountsAndReportsOnlyTheSchemaLocation() throws Exception {
        var content = mapper.readTree("""
                {"options":[{"id":"a","text":"First","correct":true},{"id":"b","text":"Second"}]}
                """);
        assertThatCode(() -> validator.validate(QuestionType.MCQ_SINGLE, content)).doesNotThrowAnyException();

        var invalid = mapper.readTree("""
                {"options":[{"id":"a","text":"First","correct":"private marker"},{"id":"b","text":"Second"}]}
                """);
        assertThatThrownBy(() -> validator.validate(QuestionType.MCQ_SINGLE, invalid))
                .isInstanceOfSatisfying(QuestionContractException.class, failure -> {
                    assertThat(failure.getField()).isEqualTo("content.options[0].correct");
                    assertThat(failure).hasMessage("Question data does not match contract v1.");
                });
    }
}
