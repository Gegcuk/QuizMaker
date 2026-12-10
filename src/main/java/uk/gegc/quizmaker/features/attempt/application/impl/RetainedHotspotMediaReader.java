package uk.gegc.quizmaker.features.attempt.application.impl;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import uk.gegc.quizmaker.features.attempt.application.ParticipantViewMediaReader;
import uk.gegc.quizmaker.features.attempt.domain.model.form.AttemptDeliveryException;
import uk.gegc.quizmaker.features.media.application.RetainedImageAvailability;
import uk.gegc.quizmaker.features.media.config.MediaStorageProperties;
import uk.gegc.quizmaker.features.media.domain.model.SavedImageException;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.QuizPublication;
import uk.gegc.quizmaker.features.quiz.domain.repository.QuizPublicationRepository;

import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import static uk.gegc.quizmaker.features.attempt.domain.model.form.AttemptDeliveryException.Reason.CORRUPT;
import static uk.gegc.quizmaker.features.attempt.domain.model.form.AttemptDeliveryException.Reason.UNSUPPORTED;

/** Resolves retained HOTSPOT bindings and checks their exact storage objects. */
@Primary
@Service
@ConditionalOnProperty(name = "quizmaker.attempts.hotspot-presentation-enabled", havingValue = "true")
public class RetainedHotspotMediaReader implements ParticipantViewMediaReader.Checked {
    private final QuizPublicationRepository publications;
    private final RetainedImageAvailability storage;
    private final MediaStorageProperties media;

    public RetainedHotspotMediaReader(QuizPublicationRepository publications, RetainedImageAvailability storage,
                                      MediaStorageProperties media) {
        this.publications = publications;
        this.storage = storage;
        this.media = media;
    }

    @Override public <T> T withVerifiedImages(Function<ParticipantViewMediaReader, T> authorizedRead) {
        // A joined read cannot release its caller's locks or verify storage independently.
        if (TransactionSynchronizationManager.isActualTransactionActive()) return authorizedRead.apply(this);
        var planned = new LinkedHashSet<RetainedImageAvailability.Reference>();
        T preliminary = authorizedRead.apply((attempt, revision, references) -> project(revision, references, object -> {
            planned.add(object);
            return Availability.AVAILABLE;
        }));
        if (planned.isEmpty()) return preliminary;

        var verified = new HashMap<RetainedImageAvailability.Reference, Probe>();
        for (var object : planned) verified.put(object, probe(object));
        // Reuse evidence only for an object still bound to currently visible content.
        return authorizedRead.apply((attempt, revision, references) -> project(revision, references, object -> {
            var outcome = verified.get(object);
            if (outcome == Probe.INCONSISTENT) throw new AttemptDeliveryException(CORRUPT);
            return outcome == Probe.REACHABLE ? Availability.AVAILABLE : Availability.UNAVAILABLE;
        }));
    }

    @Override public Map<Reference, Image> read(UUID attemptId, UUID quizRevisionId, List<Reference> references) {
        return project(quizRevisionId, references, ignored -> Availability.UNAVAILABLE);
    }

    private Map<Reference, Image> project(UUID quizRevisionId, List<Reference> references,
                                         Function<RetainedImageAvailability.Reference, Availability> availability) {
        if (references.isEmpty()) return Map.of();
        if (references.stream().anyMatch(reference -> !reference.hotspot())) throw new AttemptDeliveryException(UNSUPPORTED);
        var questionIds = references.stream().map(Reference::questionRevisionId).collect(Collectors.toSet());
        var bindings = publications.displayImages(quizRevisionId, questionIds).stream()
                .collect(Collectors.toMap(Binding::of, image -> image));
        Map<Reference, Image> result = new HashMap<>();
        for (var reference : references) {
            var binding = bindings.get(new Binding(reference.questionRevisionId(), reference.assetId()));
            if (binding == null) throw new AttemptDeliveryException(CORRUPT);
            var status = binding.readyObjectKey() == null ? Availability.UNAVAILABLE : availability.apply(
                    new RetainedImageAvailability.Reference(binding.versionId(), binding.readyObjectKey(),
                            binding.mimeType(), binding.sizeBytes()));
            var url = status == Availability.AVAILABLE
                    ? media.getCdnBaseUrl().replaceAll("/+$", "") + "/" + binding.readyObjectKey() : null;
            result.put(reference, new Image(status, url));
        }
        return Map.copyOf(result);
    }

    private Probe probe(RetainedImageAvailability.Reference object) {
        try {
            storage.verify(object);
            return Probe.REACHABLE;
        } catch (SavedImageException failure) {
            return failure.reason() == SavedImageException.Reason.CONFLICT ? Probe.INCONSISTENT : Probe.UNREACHABLE;
        }
    }

    private enum Probe { REACHABLE, UNREACHABLE, INCONSISTENT }

    private record Binding(UUID questionRevisionId, UUID assetId) {
        private static Binding of(QuizPublication.DisplayImage image) {
            return new Binding(image.questionRevisionId(), image.assetId());
        }
    }
}
