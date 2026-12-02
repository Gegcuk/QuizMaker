package uk.gegc.quizmaker.features.attempt.application.impl;

import uk.gegc.quizmaker.features.attempt.application.SectionProgressService.NavigationState;
import uk.gegc.quizmaker.features.attempt.domain.model.form.StructuredFormLayout.Membership;
import uk.gegc.quizmaker.features.attempt.domain.model.navigation.NavigationException;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy.DeliveryMode;
import uk.gegc.quizmaker.features.attempt.domain.repository.NavigationRepository;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

/** One trace identity records authorization to deliver an entire section. */
record SectionDeliveryEvidence(UUID attemptId, UUID formId, UUID firstItemId, UUID eventId) {
    static SectionDeliveryEvidence forSection(NavigationState state, UUID attemptId, UUID sectionId) {
        var formId = state.layout().formId();
        var first = state.layout().members().stream().filter(item -> sectionId.equals(item.sectionId()))
                .map(Membership::formItemId).findFirst()
                .orElseThrow(() -> new NavigationException(NavigationException.Reason.CORRUPT));
        var key = "attempt-section-delivery:" + attemptId + ':' + formId + ':' + sectionId;
        return new SectionDeliveryEvidence(attemptId, formId, first,
                UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8)));
    }

    boolean saved(NavigationRepository navigation) {
        return navigation.hasDeliveryEvent(attemptId, formId, firstItemId, eventId);
    }

    static boolean wasDelivered(NavigationRepository navigation, NavigationState state, UUID attemptId, Membership member) {
        return state.delivery() == DeliveryMode.ALL_AT_ONCE && forSection(state, attemptId, member.sectionId()).saved(navigation)
                || navigation.wasDelivered(attemptId, state.layout().formId(), member.formItemId());
    }
}
