package uk.gegc.quizmaker.features.question.application.contract.v1;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;
import uk.gegc.quizmaker.features.question.application.contract.VersionedResponseContract;
import uk.gegc.quizmaker.features.question.application.contract.VersionedScoringContract;
import uk.gegc.quizmaker.features.question.domain.model.contract.ContractResolutionException;
import uk.gegc.quizmaker.features.question.domain.model.contract.ContractScore;
import uk.gegc.quizmaker.features.question.domain.model.contract.ContractVersion;
import uk.gegc.quizmaker.features.question.domain.model.contract.OptionLayout;
import uk.gegc.quizmaker.features.question.domain.model.contract.ParticipantContent;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.QuestionRevision;

import java.util.ArrayList;
import java.util.List;

import static uk.gegc.quizmaker.features.question.domain.model.contract.ContractResolutionException.Reason.INVALID_BINDING;
import static uk.gegc.quizmaker.features.question.domain.model.contract.ContractResolutionException.Reason.UNSUPPORTED_CONTRACT;

/** An immutable scenario item with the ordinary single-choice wire shape and no answer key. */
@Component
public final class ScenarioChoiceContract implements VersionedResponseContract, VersionedScoringContract {
    public static final ContractVersion VERSION = new ContractVersion("scenario.routing-choice", 1);
    private static final ObjectMapper JSON = new ObjectMapper();

    @Override public ContractVersion version() { return VERSION; }

    @Override public void validate(QuestionRevision question, JsonNode response) {
        choices(question);
        var selection = response.path("selectedOptionId");
        require(response.isObject() && response.size() == 1 && selection.isTextual()
                && question.options().stream().anyMatch(option -> option.sourceKey().equals(selection.textValue())));
    }

    @Override public OptionLayout optionLayout(QuestionRevision question) {
        choices(question);
        return new OptionLayout(1, true, question.options().stream()
                .map(option -> new OptionLayout.Block(List.of(option.id()), OptionLayout.Pin.NONE)).toList());
    }

    @Override public ParticipantContent participantContent(QuestionRevision question) {
        return new ParticipantContent.Choices(choices(question));
    }

    @Override public ContractScore score(QuestionRevision question, JsonNode response) {
        throw new ContractResolutionException(UNSUPPORTED_CONTRACT);
    }

    private static List<ParticipantContent.Option> choices(QuestionRevision question) {
        require(question.routingChoice());
        try {
            var content = JSON.readTree(question.content());
            var labels = content.path("labels");
            require(content.isObject() && content.size() == 1 && labels.isObject()
                    && labels.size() >= 2 && labels.size() <= 100 && labels.size() == question.options().size());
            var options = new ArrayList<ParticipantContent.Option>();
            for (var option : question.options()) {
                var text = labels.path(option.sourceKey());
                require(text.isTextual() && !text.textValue().isBlank() && text.textValue().length() <= 1_000);
                options.add(new ParticipantContent.Option(option.id(), text.textValue()));
            }
            return options;
        } catch (JsonProcessingException invalid) {
            throw new ContractResolutionException(INVALID_BINDING);
        }
    }

    private static void require(boolean valid) {
        if (!valid) throw new ContractResolutionException(INVALID_BINDING);
    }
}
