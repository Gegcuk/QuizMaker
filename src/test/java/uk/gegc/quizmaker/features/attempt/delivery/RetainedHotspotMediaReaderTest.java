package uk.gegc.quizmaker.features.attempt.delivery;

import org.junit.jupiter.api.Test;
import uk.gegc.quizmaker.features.attempt.application.ParticipantViewMediaReader;
import uk.gegc.quizmaker.features.attempt.application.impl.RetainedHotspotMediaReader;
import uk.gegc.quizmaker.features.attempt.domain.model.form.AttemptDeliveryException;
import uk.gegc.quizmaker.features.media.config.MediaStorageProperties;
import uk.gegc.quizmaker.features.media.domain.model.SavedImageException;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.QuizPublication.DisplayImage;
import uk.gegc.quizmaker.features.quiz.domain.repository.QuizPublicationRepository;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class RetainedHotspotMediaReaderTest {
    private final UUID attemptId = UUID.randomUUID();
    private final UUID revisionId = UUID.randomUUID();
    private final QuizPublicationRepository publications = mock(QuizPublicationRepository.class);
    private final MediaStorageProperties media = new MediaStorageProperties();

    @Test void verifiesTheNewlyVisibleObjectAndDiscardsThePreviousObjectsOutage() {
        var first = bindImage();
        var next = bindImage();
        var visible = new AtomicReference<>(first);
        var checked = new ArrayList<UUID>();
        var reader = new RetainedHotspotMediaReader(publications, object -> {
            checked.add(object.versionId());
            if (object.versionId().equals(first.versionId())) {
                visible.set(next);
                throw new SavedImageException(SavedImageException.Reason.UNAVAILABLE);
            }
        }, media);

        var result = reader.withVerifiedImages(current -> readVisible(current, visible.get()));

        assertThat(checked).containsExactly(first.versionId(), next.versionId());
        assertThat(result).containsOnlyKeys(next.reference());
        assertThat(result.get(next.reference()).availability()).isEqualTo(ParticipantViewMediaReader.Availability.AVAILABLE);
        assertThat(result.get(next.reference()).url()).endsWith("/" + next.versionId());
    }

    @Test void repeatedChangesReturnBusyWithoutCheckingAThirdObjectOrReturningStaleContent() {
        var first = bindImage();
        var second = bindImage();
        var third = bindImage();
        var visible = new AtomicReference<>(first);
        var checked = new ArrayList<UUID>();
        var reader = new RetainedHotspotMediaReader(publications, object -> {
            checked.add(object.versionId());
            visible.set(object.versionId().equals(first.versionId()) ? second : third);
        }, media);

        assertThatThrownBy(() -> reader.withVerifiedImages(current -> readVisible(current, visible.get())))
                .isInstanceOfSatisfying(AttemptDeliveryException.class,
                        failure -> assertThat(failure.reason()).isEqualTo(AttemptDeliveryException.Reason.BUSY));
        assertThat(checked).containsExactly(first.versionId(), second.versionId());
    }

    private SavedImage bindImage() {
        var reference = new ParticipantViewMediaReader.Reference(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), null, true);
        var version = UUID.randomUUID();
        when(publications.displayImages(revisionId, Set.of(reference.questionRevisionId()))).thenReturn(List.of(
                new DisplayImage(reference.questionRevisionId(), reference.assetId(), version,
                        "retained-images/" + reference.assetId() + "/" + version, "image/png", 1024L)));
        return new SavedImage(reference, version);
    }

    private Map<ParticipantViewMediaReader.Reference, ParticipantViewMediaReader.Image> readVisible(
            ParticipantViewMediaReader reader, SavedImage image) {
        return reader.read(attemptId, revisionId, List.of(image.reference()));
    }

    private record SavedImage(ParticipantViewMediaReader.Reference reference, UUID versionId) { }
}
