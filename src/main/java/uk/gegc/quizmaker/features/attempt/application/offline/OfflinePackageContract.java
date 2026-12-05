package uk.gegc.quizmaker.features.attempt.application.offline;

import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import uk.gegc.quizmaker.features.attempt.application.AttemptAccessService;
import uk.gegc.quizmaker.features.attempt.domain.model.command.AttemptCommands.Type;
import uk.gegc.quizmaker.features.attempt.domain.model.form.FixedForm;
import uk.gegc.quizmaker.features.attempt.domain.model.form.ParticipantForm;
import uk.gegc.quizmaker.features.attempt.domain.model.lifecycle.AttemptLifecycle.Execution;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy.*;
import uk.gegc.quizmaker.features.attempt.domain.model.snapshot.PolicySnapshot;
import uk.gegc.quizmaker.features.question.domain.model.QuestionType;
import uk.gegc.quizmaker.features.question.domain.model.contract.ParticipantContent;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.QuizRevision;

import static uk.gegc.quizmaker.features.attempt.application.offline.OfflineContractException.Reason.*;
import static uk.gegc.quizmaker.features.attempt.application.offline.OfflineContractException.require;

/** D18/D19: prepares a candidate only, from current server authority and saved presentation. */
public final class OfflinePackageContract {
    public static final int VERSION = 1;
    public static final String MEDIA_TYPE = "application/vnd.quizmaker.offline-package";
    private static final Duration MAX_LIFETIME = Duration.ofDays(7);

    private OfflinePackageContract() { }

    public enum Practice { PERSONAL_FREE_PRACTICE, OTHER }

    /** The issuance adapter must explicitly supply both limits, including for small forms. */
    public record Limits(int maxItems, long maxPackageBytes) {
        public Limits {
            require(maxItems > 0 && maxPackageBytes > 0, INVALID);
        }

        public void requirePackageBytes(long bytes) {
            require(bytes > 0, INVALID);
            require(bytes <= maxPackageBytes, LIMIT);
        }
    }

    /** Only identifiers. The issuance adapter owns supported algorithms, keys, and encryption. */
    public record Protection(int algorithmVersion, int keyVersion) {
        public Protection {
            require(algorithmVersion > 0 && keyVersion > 0, INVALID);
        }
    }

    /** Server-resolved facts, never a request DTO. Empty expiry means verified to have no bound. */
    public record Eligibility(AttemptAccessService.Access access, UUID authenticatedSubjectId,
                              UUID attemptSubjectId, Practice practice, boolean explicitlyOptedIn,
                              boolean revoked, Optional<Instant> attemptExpiry, Optional<Instant> capabilityExpiry) {
        @Override public String toString() { return "OfflineEligibility[redacted]"; }
    }

    public record Header(int version, UUID packageId, UUID subjectId, UUID attemptId, UUID formId,
                         int formSchemaVersion, long issuedStateVersion, Instant issuedAt, Instant expiresAt,
                         Protection protection) {
        public Header {
            require(version == VERSION && formSchemaVersion == VERSION, UNSUPPORTED_VERSION);
            require(packageId != null && subjectId != null && attemptId != null && formId != null
                    && protection != null && issuedStateVersion >= 0 && issuedAt != null && expiresAt != null
                    && issuedAt.isBefore(expiresAt)
                    && Duration.between(issuedAt, expiresAt).compareTo(MAX_LIFETIME) <= 0, INVALID);
        }

        @Override public String toString() { return "OfflineHeader[version=" + version + "]"; }
    }

    /** The question type discriminates content, with the same saved order as participant delivery. */
    public record Manifest(Header header, ParticipantForm form, List<Type> commandTypes) {
        public Manifest {
            require(header != null && form != null && commandTypes != null, INVALID);
            require(header.formId().equals(form.id()) && header.formSchemaVersion() == form.schemaVersion(), INVALID);
            require(!form.items().isEmpty(), INELIGIBLE);
            require(form.items().stream().allMatch(OfflinePackageContract::portable), INELIGIBLE);
            require(commandTypes.equals(replayTypes(false)) || commandTypes.equals(replayTypes(true)), INVALID);
            commandTypes = List.copyOf(commandTypes);
        }

        @Override public String toString() { return "OfflineManifest[itemCount=" + form.items().size() + "]"; }
    }

    /** The caller supplies current authorization, a server-clock instant and the saved quiz revision. */
    public static Manifest prepare(UUID packageId, Instant issuedAt, Protection protection, Limits limits,
                                   Eligibility eligibility, PolicySnapshot snapshot, FixedForm saved,
                                   QuizRevision revision, ParticipantForm presentation) {
        require(issuedAt != null && limits != null, INVALID);
        require(eligibility != null && eligibility.access() != null && !eligibility.revoked()
                && eligibility.authenticatedSubjectId() != null
                && eligibility.authenticatedSubjectId().equals(eligibility.attemptSubjectId()), DENIED);
        var access = eligibility.access();
        var lifecycle = access.lifecycle();
        require(access.operation() == AttemptAccessService.Operation.VIEW && lifecycle != null
                && lifecycle.attemptId().equals(access.attemptId()) && lifecycle.rowVersion() == access.stateVersion(), DENIED);
        require(eligibility.explicitlyOptedIn() && eligibility.practice() == Practice.PERSONAL_FREE_PRACTICE
                && lifecycle.state().execution() == Execution.IN_PROGRESS, INELIGIBLE);
        require(snapshot != null && saved != null && presentation != null && snapshot.id().equals(access.policySnapshotId())
                && saved.id().equals(access.formId()) && saved.quizRevisionId().equals(access.quizRevisionId()), INELIGIBLE);
        var policy = snapshot.resolution().policy();
        require(supportedPractice(policy, saved), INELIGIBLE);
        require(revision != null && revision.flat() && saved.quizRevisionId().equals(revision.id())
                && revision.quizId().equals(access.quizId()) && revision.ownerId().equals(access.contentOwnerId()), INELIGIBLE);

        require(saved.items().size() <= limits.maxItems() && presentation.items().size() <= limits.maxItems(), LIMIT);
        requireMatchingPresentation(saved, revision, presentation);
        var expiry = expiry(issuedAt, eligibility.attemptExpiry(), eligibility.capabilityExpiry());
        var header = new Header(VERSION, packageId, eligibility.attemptSubjectId(), access.attemptId(),
                saved.id(), saved.schemaVersion(), access.stateVersion(), issuedAt, expiry, protection);
        return new Manifest(header, presentation, replayTypes(policy.submission().draftsEnabled()));
    }

    private static boolean supportedPractice(ResolvedAttemptPolicy policy, FixedForm saved) {
        return policy.content().quizRevisionId().equals(saved.quizRevisionId())
                && policy.content().formMode() == FormMode.PRECOMPUTED
                && policy.content().sections() == SectionMode.IMPLICIT_FLAT
                && policy.delivery().mode() == DeliveryMode.ALL_AT_ONCE
                && policy.navigation().mode() == NavigationMode.FREE
                && policy.access().participant() == ParticipantMode.AUTHENTICATED
                && policy.timing().mode() == TimingMode.NONE
                && policy.grading().mode() == GradingMode.BINARY
                && policy.disclosure().rules().stream().noneMatch(rule ->
                    rule.when() == ReleaseMoment.AFTER_COMPLETION && switch (rule.category()) {
                        case CORRECTNESS, QUESTION_SCORE, CORRECT_ANSWER, EXPLANATION -> true;
                        default -> false;
                    });
    }

    private static void requireMatchingPresentation(FixedForm saved, QuizRevision revision, ParticipantForm presentation) {
        require(saved.id().equals(presentation.id()) && saved.schemaVersion() == presentation.schemaVersion()
                && saved.items().size() == presentation.items().size(), INELIGIBLE);
        var selectedSources = new HashMap<UUID, QuestionType>();
        for (int i = 0; i < saved.items().size(); i++) {
            var expected = saved.items().get(i);
            var actual = presentation.items().get(i);
            require(expected.id().equals(actual.id()) && expected.position() == actual.position(), INELIGIBLE);
            selectedSources.put(expected.sourceItemId(), actual.type());
        }
        // The public projection carries inline media, but top-level attachments are read separately online.
        for (var source : revision.items()) {
            var selectedType = selectedSources.remove(source.id());
            if (selectedType != null) {
                var question = source.question();
                require(question.type() == selectedType && question.attachmentAssetId() == null
                        && question.attachmentUrl() == null, INELIGIBLE);
            }
        }
        require(selectedSources.isEmpty(), INELIGIBLE);
    }

    private static Instant expiry(Instant issuedAt, Optional<Instant> attempt, Optional<Instant> capability) {
        require(attempt != null && capability != null, INVALID);
        var expiresAt = issuedAt.isAfter(Instant.MAX.minus(MAX_LIFETIME)) ? Instant.MAX : issuedAt.plus(MAX_LIFETIME);
        if (attempt.isPresent() && attempt.get().isBefore(expiresAt)) expiresAt = attempt.get();
        if (capability.isPresent() && capability.get().isBefore(expiresAt)) expiresAt = capability.get();
        require(issuedAt.isBefore(expiresAt), EXPIRED);
        return expiresAt;
    }

    private static List<Type> replayTypes(boolean draftsEnabled) {
        return draftsEnabled
                ? List.of(Type.SAVE_DRAFT, Type.DELETE_DRAFT, Type.SUBMIT_ANSWER, Type.SUBMIT_ATTEMPT)
                : List.of(Type.SUBMIT_ANSWER, Type.SUBMIT_ATTEMPT);
    }

    private static boolean portable(ParticipantForm.Item item) {
        var content = item.content();
        // References authorized for online rendering do not supply a portable stimulus.
        return switch (item.type()) {
            case MCQ_SINGLE, MCQ_MULTI -> content instanceof ParticipantContent.Choices;
            case TRUE_FALSE -> content instanceof ParticipantContent.TrueFalse;
            case FILL_GAP -> content instanceof ParticipantContent.FillGap;
            case ORDERING -> content instanceof ParticipantContent.Ordering;
            case OPEN -> content instanceof ParticipantContent.Open;
            case MATCHING -> content instanceof ParticipantContent.Matching matching
                    && matching.left().stream().allMatch(option -> option.image() == null)
                    && matching.right().stream().allMatch(option -> option.image() == null);
            case COMPLIANCE -> content instanceof ParticipantContent.Compliance compliance
                    && compliance.statements().stream().allMatch(statement -> statement.image() == null);
            default -> false;
        };
    }
}
