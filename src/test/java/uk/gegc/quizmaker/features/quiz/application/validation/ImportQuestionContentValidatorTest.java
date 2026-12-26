package uk.gegc.quizmaker.features.quiz.application.validation;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import uk.gegc.quizmaker.features.ai.infra.schema.QuestionSchemaRegistry;
import uk.gegc.quizmaker.features.question.application.QuestionContractException;
import uk.gegc.quizmaker.features.question.application.QuestionContracts;
import uk.gegc.quizmaker.features.question.domain.model.QuestionType;
import uk.gegc.quizmaker.features.question.infra.mapping.QuestionImportMapper;
import uk.gegc.quizmaker.features.quiz.infra.repository.JdbcImportQuestionContent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

class ImportQuestionContentValidatorTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private final ImportQuestionContentValidator validator =
            new ImportQuestionContentValidator(new QuestionSchemaRegistry(mapper),
                    new QuestionImportMapper(mapper), mock(JdbcImportQuestionContent.class));

    @ParameterizedTest
    @EnumSource(value = QuestionType.class, names = "HOTSPOT", mode = EnumSource.Mode.EXCLUDE)
    void acceptsThePublishedAuthorExampleForEachImportableFamily(QuestionType type) {
        var example = QuestionContracts.example(type, QuestionContracts.View.AUTHOR);
        assertThatCode(() -> validator.validate(type, example)).doesNotThrowAnyException();
    }

    @ParameterizedTest
    @CsvSource({
            "OPEN, answer",
            "TRUE_FALSE, answer",
            "MCQ_SINGLE, options",
            "FILL_GAP, text",
            "ORDERING, items",
            "COMPLIANCE, statements",
            "MATCHING, left"
    })
    void reportsTheNameOfAMissingRequiredField(QuestionType type, String field) {
        assertThatThrownBy(() -> validator.validate(type, mapper.createObjectNode()))
                .isInstanceOfSatisfying(QuestionContractException.class,
                        failure -> assertThat(failure.getField()).isEqualTo("content." + field));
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
