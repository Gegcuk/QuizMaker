package uk.gegc.quizmaker.features.attempt.application.impl;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Service;
import uk.gegc.quizmaker.features.attempt.application.ParticipantViewMediaReader;
import uk.gegc.quizmaker.features.attempt.domain.model.form.AttemptDeliveryException;
import uk.gegc.quizmaker.features.media.config.MediaStorageProperties;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.QuizPublication;
import uk.gegc.quizmaker.features.quiz.domain.repository.QuizPublicationRepository;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

import static uk.gegc.quizmaker.features.attempt.domain.model.form.AttemptDeliveryException.Reason.CORRUPT;
import static uk.gegc.quizmaker.features.attempt.domain.model.form.AttemptDeliveryException.Reason.UNSUPPORTED;

/** Resolves retained HOTSPOT metadata inside the authorized read. Public delivery also requires #831 and #609. */
@Primary
@Service
@ConditionalOnProperty(name = "quizmaker.attempts.hotspot-presentation-enabled", havingValue = "true")
public class RetainedHotspotMediaReader implements ParticipantViewMediaReader {
    private final QuizPublicationRepository publications;
    private final MediaStorageProperties media;

    public RetainedHotspotMediaReader(QuizPublicationRepository publications, MediaStorageProperties media) {
        this.publications = publications;
        this.media = media;
    }

    @Override public Map<Reference, Image> read(UUID attemptId, UUID quizRevisionId, List<Reference> references) {
        if (references.isEmpty()) return Map.of();
        if (references.stream().anyMatch(reference -> !reference.hotspot())) throw new AttemptDeliveryException(UNSUPPORTED);
        var questionIds = references.stream().map(Reference::questionRevisionId).collect(Collectors.toSet());
        var bindings = publications.displayImages(quizRevisionId, questionIds).stream()
                .collect(Collectors.toMap(Binding::of, image -> image));
        Map<Reference, Image> result = new HashMap<>();
        for (var reference : references) {
            var binding = bindings.get(new Binding(reference.questionRevisionId(), reference.assetId()));
            if (binding == null) throw new AttemptDeliveryException(CORRUPT);
            var image = binding.readyObjectKey() == null
                    ? new Image(Availability.UNAVAILABLE, null)
                    : new Image(Availability.AVAILABLE,
                            media.getCdnBaseUrl().replaceAll("/+$", "") + "/" + binding.readyObjectKey());
            result.put(reference, image);
        }
        return Map.copyOf(result);
    }

    private record Binding(UUID questionRevisionId, UUID assetId) {
        private static Binding of(QuizPublication.DisplayImage image) {
            return new Binding(image.questionRevisionId(), image.assetId());
        }
    }
}
