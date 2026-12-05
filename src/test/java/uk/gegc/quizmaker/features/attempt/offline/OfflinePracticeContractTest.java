package uk.gegc.quizmaker.features.attempt.offline;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.json.JsonMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.HashMap;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.IntStream;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import uk.gegc.quizmaker.features.attempt.application.AttemptAccessService.Access;
import uk.gegc.quizmaker.features.attempt.application.AttemptAccessService.Operation;
import uk.gegc.quizmaker.features.attempt.application.impl.AttemptPolicyResolverImpl;
import uk.gegc.quizmaker.features.attempt.application.impl.AttemptPresetServiceImpl;
import uk.gegc.quizmaker.features.attempt.application.offline.OfflineContractException;
import uk.gegc.quizmaker.features.attempt.application.offline.OfflinePackageContract;
import uk.gegc.quizmaker.features.attempt.application.offline.OfflinePackageContract.*;
import uk.gegc.quizmaker.features.attempt.application.offline.OfflinePackageKeys;
import uk.gegc.quizmaker.features.attempt.application.offline.OfflineReplayContract;
import uk.gegc.quizmaker.features.attempt.application.offline.OfflineReplayContract.*;
import uk.gegc.quizmaker.features.attempt.domain.model.command.AttemptCommands.Type;
import uk.gegc.quizmaker.features.attempt.domain.model.form.FixedForm;
import uk.gegc.quizmaker.features.attempt.domain.model.form.ParticipantForm;
import uk.gegc.quizmaker.features.attempt.domain.model.lifecycle.AttemptLifecycle.AnswerCollection;
import uk.gegc.quizmaker.features.attempt.domain.model.lifecycle.AttemptLifecycle.CommandIdentity;
import uk.gegc.quizmaker.features.attempt.domain.model.lifecycle.AttemptLifecycle.Execution;
import uk.gegc.quizmaker.features.attempt.domain.model.lifecycle.AttemptLifecycle.State;
import uk.gegc.quizmaker.features.attempt.domain.model.lifecycle.LifecycleState;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy.*;
import uk.gegc.quizmaker.features.attempt.domain.model.preset.BuiltInPracticePreset;
import uk.gegc.quizmaker.features.attempt.domain.model.receipt.CommandReceipt.Acknowledgement;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.PolicyResolutionRequest;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.PolicyResolutionRequest.*;
import uk.gegc.quizmaker.features.attempt.domain.model.snapshot.PolicySnapshot;
import uk.gegc.quizmaker.features.attempt.infra.offline.OfflineManifestJson;
import uk.gegc.quizmaker.features.attempt.infra.offline.AesGcmOfflinePackageCrypto;
import uk.gegc.quizmaker.features.question.domain.model.Difficulty;
import uk.gegc.quizmaker.features.question.domain.model.QuestionType;
import uk.gegc.quizmaker.features.question.domain.model.contract.ParticipantContent;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.QuestionRevision;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.QuizRevision;

import static org.assertj.core.api.Assertions.*;
import static uk.gegc.quizmaker.features.attempt.application.offline.OfflineContractException.Reason.*;

class OfflinePracticeContractTest {
    private static final UUID PACKAGE_ID = id("package");
    private static final UUID SUBJECT = id("subject");
    private static final UUID ATTEMPT = id("attempt");
    private static final UUID FORM = id("form");
    private static final UUID QUIZ = id("quiz");
    private static final UUID AUTHOR = id("author");
    private static final UUID REVISION = id("revision");
    private static final UUID SNAPSHOT = id("snapshot");
    private static final UUID FIRST_ITEM = id("first");
    private static final UUID SECOND_ITEM = id("second");
    private static final UUID FIRST_SOURCE = id("first-source");
    private static final UUID SECOND_SOURCE = id("second-source");
    private static final Instant NOW = Instant.parse("2026-11-10T10:00:00Z");
    private static final Limits LIMITS = new Limits(2, 4096);
    private static final Protection PROTECTION = new Protection(2, 3);
    private static final FixedForm FIXED = new FixedForm(FORM, 1, REVISION, List.of(
            new FixedForm.Item(FIRST_ITEM, FIRST_SOURCE, 0),
            new FixedForm.Item(SECOND_ITEM, SECOND_SOURCE, 3)));
    private static final QuizRevision.Item FIRST_SOURCE_ITEM = source(FIRST_SOURCE, 0, QuestionType.MCQ_SINGLE, null, null);
    private static final QuizRevision.Item SECOND_SOURCE_ITEM = source(SECOND_SOURCE, 1, QuestionType.TRUE_FALSE, null, null);
    private static final QuizRevision SAVED_REVISION = revision(FIRST_SOURCE_ITEM, SECOND_SOURCE_ITEM);
    private static final ParticipantForm FORM_VIEW = new ParticipantForm(FORM, 1, List.of(
            new ParticipantForm.Item(FIRST_ITEM, 0, QuestionType.MCQ_SINGLE, "Which word means café?",
                    new ParticipantContent.Choices(List.of(
                            new ParticipantContent.Option(id("second-option"), "té"),
                            new ParticipantContent.Option(id("first-option"), "cà phê")))),
            new ParticipantForm.Item(SECOND_ITEM, 3, QuestionType.TRUE_FALSE, "Continue?",
                    new ParticipantContent.TrueFalse())));

    @Test
    void buildsTheSameSafeManifestWithExactSavedOrderAndProtectionVersions() throws Exception {
        var manifest = prepare();
        var bytes = encode(manifest);
        assertThat(encode(prepare())).isEqualTo(bytes);
        var root = new JsonMapper().readTree(bytes);
        assertThat(fields(root)).containsExactlyInAnyOrder("commandTypes", "form", "header");
        assertThat(fields(root.get("header"))).containsExactlyInAnyOrder("version", "packageId", "subjectId",
                "attemptId", "formId", "formSchemaVersion", "issuedStateVersion", "issuedAt", "expiresAt", "protection");
        assertThat(root.at("/header/protection/algorithmVersion").asInt()).isEqualTo(2);
        assertThat(root.at("/header/protection/keyVersion").asInt()).isEqualTo(3);
        assertThat(root.at("/header/expiresAt").asText()).isEqualTo(NOW.plus(Duration.ofDays(7)).toString());
        assertThat(root.at("/form/items/0/id").asText()).isEqualTo(FIRST_ITEM.toString());
        assertThat(root.at("/form/items/1/position").asInt()).isEqualTo(3);
        assertThat(root.at("/form/items/0/content/options/0/text").asText()).isEqualTo("té");
        assertThat(root.at("/form/items/0/content/options/1/text").asText()).isEqualTo("cà phê");
        assertThat(fields(root.at("/form/items/0"))).containsExactlyInAnyOrder("id", "position", "type", "questionText", "content");
        assertThat(fields(root.at("/form/items/0/content/options/0"))).containsExactlyInAnyOrder("id", "text");
        assertThat(new String(bytes, StandardCharsets.UTF_8)).doesNotContain("correct", "explanation", "sourceItemId",
                "capability", "provenance", "deviceId", "assetId", "policySnapshotId");
        assertThat(manifest.commandTypes()).containsExactly(Type.SUBMIT_ANSWER, Type.SUBMIT_ATTEMPT);
        assertThat(manifest.toString()).doesNotContain("café", SUBJECT.toString());
    }

    @Test
    void earlierServerExpiryBoundsThePackageAndTheBoundaryIsExclusive() {
        var expiry = prepare(eligibility(Practice.PERSONAL_FREE_PRACTICE, true, SUBJECT, false,
                Optional.of(NOW.plusSeconds(150)), Optional.of(NOW.plusSeconds(90))), snapshot(), FORM_VIEW, LIMITS);
        assertThat(expiry.header().expiresAt()).isEqualTo(NOW.plusSeconds(90));
        rejected(() -> prepare(eligibility(Practice.PERSONAL_FREE_PRACTICE, true, SUBJECT, false,
                Optional.of(NOW), Optional.empty()), snapshot(), FORM_VIEW, LIMITS), EXPIRED);
    }

    @Test
    void accessDenialAndRevocationExposeTheSameReason() {
        rejected(() -> prepare(eligibility(Practice.PERSONAL_FREE_PRACTICE, true, id("other"), false,
                Optional.empty(), Optional.empty()), snapshot(), FORM_VIEW, LIMITS), DENIED);
        rejected(() -> prepare(eligibility(Practice.PERSONAL_FREE_PRACTICE, true, SUBJECT, true,
                Optional.empty(), Optional.empty()), snapshot(), FORM_VIEW, LIMITS), DENIED);
    }

    @Test
    void requiresOptInAndPersonalActivePracticeWithCompleteSavedEvidence() {
        rejected(() -> prepare(eligibility(Practice.OTHER, true, SUBJECT, false, Optional.empty(), Optional.empty()),
                snapshot(), FORM_VIEW, LIMITS), INELIGIBLE);
        rejected(() -> prepare(eligibility(Practice.PERSONAL_FREE_PRACTICE, false, SUBJECT, false,
                Optional.empty(), Optional.empty()), snapshot(), FORM_VIEW, LIMITS), INELIGIBLE);
        rejected(() -> prepare(eligible(), null, FORM_VIEW, LIMITS), INELIGIBLE);
        rejected(() -> prepare(eligible(), snapshot(), new ParticipantForm(FORM, 1, List.of(FORM_VIEW.items().get(0))),
                LIMITS), INELIGIBLE);
        rejected(() -> prepare(eligible(), new PolicySnapshot(id("other-snapshot"), snapshot().resolution()),
                FORM_VIEW, LIMITS), INELIGIBLE);
        var closed = new Eligibility(access(lifecycle(4, Execution.SUBMITTED)), SUBJECT, SUBJECT,
                Practice.PERSONAL_FREE_PRACTICE, true, false, Optional.empty(), Optional.empty());
        rejected(() -> prepare(closed, snapshot(), FORM_VIEW, LIMITS), INELIGIBLE);
    }

    @Test
    void rejectsTimedProgressiveAndProtectedDelayedFeedbackPolicies() {
        var timed = new TimingPolicy(TimingMode.TOTAL_ATTEMPT, Duration.ofMinutes(5), null);
        var timing = author(new AllowedChoices(Set.of(), Set.of(), Set.of(), Set.of(), Set.of(), Set.of(), Set.of(), Set.of(timed)),
                new TimingChoice(timed));
        rejected(() -> prepare(eligible(), snapshot(FormMode.PRECOMPUTED, List.of(timing)), FORM_VIEW, LIMITS), INELIGIBLE);
        rejected(() -> prepare(eligible(), snapshot(FormMode.PROGRESSIVE, List.of()), FORM_VIEW, LIMITS), INELIGIBLE);
        var editable = new EditableResponsesChoice(false);
        var draftOptions = new AllowedChoices(Set.of(), Set.of(), Set.of(true), Set.of(), Set.of(), Set.of(), Set.of(),
                Set.of(), Set.of(editable));
        rejected(() -> prepare(eligible(), snapshot(FormMode.PRECOMPUTED,
                List.of(author(draftOptions, new DraftsChoice(true), editable))), FORM_VIEW, LIMITS), INELIGIBLE);
    }

    @Test
    void fullDeliveryDoesNotMakeSequentialNavigationOfflineEligible() {
        var navigation = new NavigationPolicy(NavigationMode.SEQUENTIAL, new NavigationRules(1, false, true));
        var sequential = author(new AllowedChoices(Set.of(), Set.of(), Set.of(), Set.of(navigation)),
                new NavigationChoice(navigation));
        var snapshot = snapshot(FormMode.PRECOMPUTED, List.of(sequential));
        assertThat(snapshot.resolution().policy().delivery().mode()).isEqualTo(DeliveryMode.ALL_AT_ONCE);
        rejected(() -> prepare(eligible(), snapshot, FORM_VIEW, LIMITS), INELIGIBLE);
    }

    @Test
    void privateDraftReplayUsesTheSavedPolicyInsteadOfAnOfflineOverride() {
        var draft = author(new AllowedChoices(Set.of(), Set.of(), Set.of(true)), new DraftsChoice(true));
        var manifest = prepare(eligible(), snapshot(FormMode.PRECOMPUTED, List.of(draft)), FORM_VIEW, LIMITS);
        assertThat(manifest.commandTypes()).containsExactly(Type.SAVE_DRAFT, Type.DELETE_DRAFT, Type.SUBMIT_ANSWER,
                Type.SUBMIT_ATTEMPT);
        var command = command(Type.SAVE_DRAFT, 1, 1, FIRST_ITEM, 32);
        assertDecision(manifest, queue(command), current(1, 1, CommandIdentity.FRESH), NOW, Outcome.FORWARD, null);
        assertDecision(prepare(), queue(command), current(1, 1, CommandIdentity.FRESH), NOW, Outcome.RESYNC,
                ResyncReason.CONFLICT);
    }

    @Test
    void retainedOnlineMediaWithoutPortableContentCannotProduceAnIncompletePackage() {
        var image = new ParticipantContent.ComplianceImage(id("retained-asset"), 20, 20, "image/png");
        var compliance = new ParticipantContent.Compliance(List.of(
                new ParticipantContent.ComplianceStatement(id("image-statement"), null, image),
                new ParticipantContent.ComplianceStatement(id("text-statement"), "Text", null)));
        var imageForm = new ParticipantForm(FORM, 1, List.of(FORM_VIEW.items().get(0),
                new ParticipantForm.Item(SECOND_ITEM, 3, QuestionType.COMPLIANCE, "Stimulus", compliance)));
        var source = revision(FIRST_SOURCE_ITEM, source(SECOND_SOURCE, 1, QuestionType.COMPLIANCE, null, null));
        rejected(() -> prepare(eligible(), snapshot(), source, imageForm, LIMITS), INELIGIBLE);
    }

    @Test
    void detectsTopLevelAttachmentsFromTheSavedSourceEvenWhenTheProjectionIsTextOnly() {
        var attachment = id("retained-top-level-asset");
        var assetOnly = source(SECOND_SOURCE, 1, QuestionType.TRUE_FALSE, attachment, null);
        var urlOnly = source(SECOND_SOURCE, 1, QuestionType.TRUE_FALSE, null, "https://example.test/saved-image.png");
        for (var selected : List.of(assetOnly, urlOnly)) {
            var saved = revision(FIRST_SOURCE_ITEM, selected);
            rejected(() -> prepare(eligible(), snapshot(), saved, FORM_VIEW, LIMITS), INELIGIBLE);
        }
        var unselected = source(id("other-source"), 2, QuestionType.TRUE_FALSE, attachment, null);
        var saved = revision(FIRST_SOURCE_ITEM, SECOND_SOURCE_ITEM, unselected);
        assertThat(prepare(eligible(), snapshot(), saved, FORM_VIEW, LIMITS).form()).isEqualTo(FORM_VIEW);
    }

    @Test
    void rejectsMissingOrMismatchedRevisionEvidenceForTheSelectedItems() {
        rejected(() -> prepare(eligible(), snapshot(), null, FORM_VIEW, LIMITS), INELIGIBLE);
        var missing = revision(FIRST_SOURCE_ITEM);
        rejected(() -> prepare(eligible(), snapshot(), missing, FORM_VIEW, LIMITS), INELIGIBLE);
        var wrongType = revision(FIRST_SOURCE_ITEM, source(SECOND_SOURCE, 1, QuestionType.OPEN, null, null));
        rejected(() -> prepare(eligible(), snapshot(), wrongType, FORM_VIEW, LIMITS), INELIGIBLE);
        var foreign = new QuizRevision(id("other-revision"), QUIZ, AUTHOR, 1, "Other", null, NOW, SAVED_REVISION.items());
        rejected(() -> prepare(eligible(), snapshot(), foreign, FORM_VIEW, LIMITS), INELIGIBLE);
    }

    @Test
    void packageLimitsRequireExplicitValuesAndCountActualUtf8Bytes() {
        rejected(() -> new Limits(0, 64), INVALID);
        rejected(() -> new Limits(2, 0), INVALID);
        rejected(() -> prepare(eligible(), snapshot(), FORM_VIEW, null), INVALID);
        rejected(() -> prepare(eligible(), snapshot(), FORM_VIEW, new Limits(1, 4096)), LIMIT);
        var manifest = prepare();
        long bytes = encode(manifest).length;
        assertThat(OfflineManifestJson.write(manifest, new Limits(2, bytes), OutputStream.nullOutputStream())).isEqualTo(bytes);
        rejected(() -> OfflineManifestJson.write(manifest, new Limits(2, bytes - 1), OutputStream.nullOutputStream()), LIMIT);
        rejected(() -> new Limits(2, bytes).requirePackageBytes(bytes + 1), LIMIT);
    }

    @Test
    void protectionAuthenticatesTheExactSavedManifestAndEnforcesTheFinalEnvelopeLimit() throws Exception {
        var keys = new IssuanceKeys();
        keys.rotateTo(1);
        var crypto = keys.crypto();
        var sealer = crypto.active();
        var manifest = forProtection(sealer.protection());
        var command = id("issue command");
        var expected = encode(manifest);
        var exact = new Limits(LIMITS.maxItems(), expected.length + 28);
        var encrypted = sealer.seal(manifest, command, exact);
        assertThat(encrypted).hasSize(expected.length + 28);
        assertThat(new String(encrypted, StandardCharsets.ISO_8859_1)).doesNotContain("Which word", "Continue?");
        assertThat(decryptFixture(keys.active().orElseThrow().key(), manifest.header(), command, encrypted))
                .isEqualTo(expected);
        assertThat(crypto.authenticate(manifest.header(), command, encrypted)).isEqualTo(2);
        assertThat(sealer.seal(manifest, command, exact)).isNotEqualTo(encrypted);
        rejected(() -> sealer.seal(manifest, command, new Limits(LIMITS.maxItems(), exact.maxPackageBytes() - 1)), LIMIT);
    }

    @Test
    void protectionRejectsChangedCiphertextAndBindingAndDoesNotFallBackToAnotherKey() throws Exception {
        var keys = new IssuanceKeys();
        keys.rotateTo(1);
        var crypto = keys.crypto();
        var sealer = crypto.active();
        var manifest = forProtection(sealer.protection());
        var command = id("issue command");
        var encrypted = sealer.seal(manifest, command, LIMITS);
        var damaged = encrypted.clone();
        damaged[damaged.length - 1] ^= 1;
        rejected(() -> crypto.authenticate(manifest.header(), command, damaged), DENIED);
        rejected(() -> crypto.authenticate(manifest.header(), id("changed command"), encrypted), DENIED);
        var header = manifest.header();
        var changedExpiry = new Header(header.version(), header.packageId(), header.subjectId(), header.attemptId(),
                header.formId(), header.formSchemaVersion(), header.issuedStateVersion(), header.issuedAt(),
                header.expiresAt().minusSeconds(1), header.protection());
        rejected(() -> crypto.authenticate(changedExpiry, command, encrypted), DENIED);
        rejected(() -> crypto.authenticate(forProtection(new Protection(99, 1)).header(), command, encrypted),
                UNSUPPORTED_VERSION);

        keys.rotateTo(2);
        crypto.authenticate(manifest.header(), command, encrypted);
        var newSealer = crypto.active();
        var newManifest = forProtection(newSealer.protection());
        var current = newSealer.seal(newManifest, command, LIMITS);
        crypto.authenticate(newManifest.header(), command, current);
        rejected(() -> crypto.authenticate(newManifest.header(), command, encrypted), DENIED);
        keys.readable.remove(1);
        rejected(() -> crypto.authenticate(manifest.header(), command, encrypted), UNAVAILABLE);
        crypto.authenticate(newManifest.header(), command, current);
    }

    private static Manifest forProtection(Protection protection) {
        return OfflinePackageContract.prepare(PACKAGE_ID, NOW, protection, LIMITS,
                eligible(), snapshot(), FIXED, SAVED_REVISION, FORM_VIEW);
    }

    private static byte[] decryptFixture(SecretKey key, Header header, UUID command, byte[] ciphertext) throws Exception {
        var decoder = Cipher.getInstance("AES/GCM/NoPadding");
        decoder.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, ciphertext, 0, 12));
        decoder.updateAAD("quizmaker.offline.issuance.v1".getBytes(StandardCharsets.US_ASCII));
        var metadata = ByteBuffer.allocate(128);
        metadata.putInt(1).putInt(1).putInt(1).putInt(1);
        for (var id : List.of(PACKAGE_ID, SUBJECT, ATTEMPT, FORM, command))
            metadata.putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits());
        metadata.putLong(header.issuedStateVersion());
        metadata.putLong(NOW.getEpochSecond()).putInt(0);
        metadata.putLong(NOW.plus(Duration.ofDays(7)).getEpochSecond()).putInt(0);
        decoder.updateAAD(metadata.array());
        return decoder.doFinal(ciphertext, 12, ciphertext.length - 12);
    }

    private static final class IssuanceKeys implements OfflinePackageKeys {
        private int activeVersion;
        private final HashMap<Integer, SecretKey> readable = new HashMap<>();

        void rotateTo(int version) throws Exception {
            var generator = KeyGenerator.getInstance("AES");
            generator.init(256);
            readable.put(version, generator.generateKey());
            activeVersion = version;
        }

        public Optional<Active> active() { return readable(activeVersion).map(key -> new Active(activeVersion, key)); }
        public Optional<SecretKey> readable(int version) { return Optional.ofNullable(readable.get(version)); }

        AesGcmOfflinePackageCrypto crypto() {
            var factory = new StaticListableBeanFactory();
            factory.addBean("fixtureKeys", this);
            return new AesGcmOfflinePackageCrypto(factory.getBeanProvider(OfflinePackageKeys.class));
        }
    }

    @Test
    void validatesEveryVersionAndD09BatchBoundBeforeTheFirstCommand() {
        rejected(() -> new Queue(2, PACKAGE_ID, List.of(command(Type.SUBMIT_ANSWER, 1, 1, FIRST_ITEM, 0)), 100),
                UNSUPPORTED_VERSION);
        var unknown = new QueuedCommand(2, 1, id("command"), Type.SUBMIT_ANSWER, FIRST_ITEM, 1, 0);
        rejected(() -> queue(unknown), UNSUPPORTED_VERSION);
        var commands = IntStream.rangeClosed(1, 500).mapToObj(i -> command(Type.SUBMIT_ANSWER, i, i, FIRST_ITEM, 0)).toList();
        assertThat(new Queue(1, PACKAGE_ID, commands, 5L * 1024 * 1024).commands()).hasSize(500);
        rejected(() -> new Queue(1, PACKAGE_ID, commands, 5L * 1024 * 1024 + 1), LIMIT);
        var tooMany = IntStream.rangeClosed(1, 501).mapToObj(i -> command(Type.SUBMIT_ANSWER, i, i, FIRST_ITEM, 0)).toList();
        rejected(() -> new Queue(1, PACKAGE_ID, tooMany, 64000), LIMIT);
        var maxText = command(Type.SUBMIT_ANSWER, 1, 1, FIRST_ITEM, 32768);
        assertThat(new Queue(1, PACKAGE_ID, List.of(maxText), 33000).commands()).containsExactly(maxText);
        var tooMuchText = command(Type.SUBMIT_ANSWER, 1, 1, FIRST_ITEM, 32769);
        rejected(() -> new Queue(1, PACKAGE_ID, List.of(tooMuchText), 33000), LIMIT);
        rejected(() -> new Header(2, PACKAGE_ID, SUBJECT, ATTEMPT, FORM, 1, 1, NOW, NOW.plusSeconds(2), PROTECTION),
                UNSUPPORTED_VERSION);
    }

    @Test
    void validatesDuplicateOrderAndSingleTerminalPayloadFreeCommand() {
        var answer = command(Type.SUBMIT_ANSWER, 1, 1, FIRST_ITEM, 100);
        var submit = command(Type.SUBMIT_ATTEMPT, 2, 2, null, 0);
        assertThat(queue(answer, submit).commands()).containsExactly(answer, submit);
        rejected(() -> queue(answer, answer), INVALID);
        rejected(() -> queue(answer, command(Type.SUBMIT_ANSWER, 3, 1, FIRST_ITEM, 0)), SEQUENCE_GAP);
        rejected(() -> queue(submit, command(Type.SUBMIT_ANSWER, 3, 1, FIRST_ITEM, 0)), INVALID);
        rejected(() -> queue(command(Type.SUBMIT_ATTEMPT, 1, 1, FIRST_ITEM, 1)), INVALID);
        rejected(() -> queue(command(Type.START, 1, 1, null, 0)), INVALID);
    }

    @Test
    void usesCurrentStateAndSequenceAndOnlyCommittedIdenticalReceipts() {
        var manifest = prepare();
        var queue = queue(command(Type.SUBMIT_ANSWER, 1, 1, FIRST_ITEM, 100));
        assertDecision(manifest, queue, current(1, 1, CommandIdentity.FRESH), NOW, Outcome.FORWARD, null);
        assertDecision(manifest, queue, current(2, 2, CommandIdentity.VERIFIED_IDENTICAL), NOW, Outcome.RETURN_RECEIPT, null);
        assertDecision(manifest, queue, current(2, 2, CommandIdentity.CONFLICTING), NOW, Outcome.RESYNC, ResyncReason.CONFLICT);
        assertDecision(manifest, queue, current(1, 1, CommandIdentity.VERIFIED_IDENTICAL), NOW, Outcome.RESYNC, ResyncReason.CONFLICT);
        var stale = OfflineReplayContract.decide(manifest, queue, 0, current(2, 1, CommandIdentity.FRESH), NOW);
        assertThat(stale).isEqualTo(new Decision(Outcome.RESYNC, ResyncReason.STALE_STATE, new Cursor(1, 2)));
        var gap = queue(command(Type.SUBMIT_ANSWER, 2, 1, FIRST_ITEM, 0));
        assertDecision(manifest, gap, current(1, 1, CommandIdentity.FRESH), NOW, Outcome.RESYNC, ResyncReason.SEQUENCE_GAP);
    }

    @Test
    void completedAttemptOnlyReturnsTheOriginalAuthorizedReceipt() {
        var manifest = prepare();
        var queue = queue(command(Type.SUBMIT_ATTEMPT, 1, 1, null, 0));
        var terminal = lifecycle(2, Execution.SUBMITTED);
        assertDecision(manifest, queue, submitReplay(terminal, submitAcknowledgement(ATTEMPT, 2)), NOW,
                Outcome.RETURN_RECEIPT, null);
        assertDecision(manifest, queue, new OnlineState(true, false, SUBJECT, FORM, 1, terminal, 1,
                CommandIdentity.FRESH, Optional.empty(), null), NOW, Outcome.RESYNC, ResyncReason.STALE_STATE);
    }

    @Test
    void matchingFinalSubmitReceiptCannotConfirmAnAttemptThatIsStillActive() {
        var manifest = prepare();
        var queue = queue(command(Type.SUBMIT_ATTEMPT, 1, 1, null, 0));
        var active = submitReplay(lifecycle(2, Execution.IN_PROGRESS), submitAcknowledgement(ATTEMPT, 2));
        var decision = OfflineReplayContract.decide(manifest, queue, 0, active, NOW);
        assertThat(decision).isEqualTo(new Decision(Outcome.RESYNC, ResyncReason.STALE_STATE, new Cursor(2, 2)));
        assertDecision(manifest, queue, current(1, 1, CommandIdentity.FRESH), NOW, Outcome.FORWARD, null);
    }

    @Test
    void matchingFinalSubmitReceiptRequiresTheExactCurrentTerminalVersion() {
        var manifest = prepare();
        var queue = queue(command(Type.SUBMIT_ATTEMPT, 1, 1, null, 0));
        var originalAcknowledgement = submitAcknowledgement(ATTEMPT, 2);
        for (long terminalVersion : List.of(1L, 3L)) {
            var state = submitReplay(lifecycle(terminalVersion, Execution.SUBMITTED), originalAcknowledgement);
            assertThat(OfflineReplayContract.decide(manifest, queue, 0, state, NOW))
                    .isEqualTo(new Decision(Outcome.RESYNC, ResyncReason.STALE_STATE, new Cursor(2, terminalVersion)));
        }
    }

    @Test
    void finalSubmitReplayRequiresAnAcknowledgementForThisAttemptAndTransition() {
        var manifest = prepare();
        var queue = queue(command(Type.SUBMIT_ATTEMPT, 1, 1, null, 0));
        var terminal = lifecycle(2, Execution.SUBMITTED);
        assertDecision(manifest, queue, submitReplay(terminal, null), NOW, Outcome.RESYNC, ResyncReason.STALE_STATE);
        assertDecision(manifest, queue, submitReplay(terminal, submitAcknowledgement(id("other-attempt"), 2)), NOW,
                Outcome.RESYNC, ResyncReason.STALE_STATE);
        var inconsistent = submitReplay(lifecycle(3, Execution.SUBMITTED), submitAcknowledgement(ATTEMPT, 3));
        assertDecision(manifest, queue, inconsistent, NOW, Outcome.RESYNC, ResyncReason.STALE_STATE);
    }

    @Test
    void reauthorizesBeforeReturningAnyReceiptAndDoesNotUseClientTime() {
        var manifest = prepare();
        var queue = queue(command(Type.SUBMIT_ANSWER, 1, 1, FIRST_ITEM, 0));
        var state = current(2, 2, CommandIdentity.VERIFIED_IDENTICAL);
        assertDecision(manifest, queue, state, manifest.header().expiresAt(), Outcome.RESYNC, ResyncReason.EXPIRED);
        assertDecision(manifest, queue, state, NOW.minusNanos(1), Outcome.RESYNC, ResyncReason.UNAVAILABLE);
        assertDecision(manifest, queue, new OnlineState(true, false, SUBJECT, FORM, 1, state.lifecycle(), 2,
                CommandIdentity.VERIFIED_IDENTICAL, Optional.of(NOW), null), NOW, Outcome.RESYNC, ResyncReason.EXPIRED);
        var denied = new Decision(Outcome.RESYNC, ResyncReason.UNAVAILABLE, null);
        for (var wrong : List.of(
                new OnlineState(false, false, SUBJECT, FORM, 1, state.lifecycle(), 2, state.identity(), Optional.empty(), null),
                new OnlineState(true, true, SUBJECT, FORM, 1, state.lifecycle(), 2, state.identity(), Optional.empty(), null),
                new OnlineState(true, false, id("other-subject"), FORM, 1, state.lifecycle(), 2, state.identity(), Optional.empty(), null),
                new OnlineState(true, false, SUBJECT, id("other-form"), 1, state.lifecycle(), 2, state.identity(), Optional.empty(), null),
                new OnlineState(true, false, SUBJECT, FORM, 2, state.lifecycle(), 2, state.identity(), Optional.empty(), null))) {
            assertThat(OfflineReplayContract.decide(manifest, queue, 0, wrong, NOW)).isEqualTo(denied);
        }
        assertThat(OfflineReplayContract.decide(manifest, new Queue(1, id("other-package"), queue.commands(), 100),
                0, state, NOW)).isEqualTo(denied);
    }

    private static Manifest prepare() { return prepare(eligible(), snapshot(), FORM_VIEW, LIMITS); }

    private static Manifest prepare(Eligibility eligibility, PolicySnapshot snapshot, ParticipantForm form, Limits limits) {
        return prepare(eligibility, snapshot, SAVED_REVISION, form, limits);
    }

    private static Manifest prepare(Eligibility eligibility, PolicySnapshot snapshot, QuizRevision revision,
                                    ParticipantForm form, Limits limits) {
        return OfflinePackageContract.prepare(PACKAGE_ID, NOW, PROTECTION, limits, eligibility, snapshot, FIXED,
                revision, form);
    }

    private static Eligibility eligible() {
        return eligibility(Practice.PERSONAL_FREE_PRACTICE, true, SUBJECT, false, Optional.empty(), Optional.empty());
    }

    private static Eligibility eligibility(Practice practice, boolean optIn, UUID actor, boolean revoked,
                                           Optional<Instant> attemptExpiry, Optional<Instant> capabilityExpiry) {
        return new Eligibility(access(lifecycle(1, Execution.IN_PROGRESS)), actor, SUBJECT, practice,
                optIn, revoked, attemptExpiry, capabilityExpiry);
    }

    private static Access access(LifecycleState lifecycle) {
        return new Access(ATTEMPT, Operation.VIEW, QUIZ, REVISION, FORM, SNAPSHOT, lifecycle.rowVersion(),
                AUTHOR, lifecycle, true);
    }

    private static PolicySnapshot snapshot() { return snapshot(FormMode.PRECOMPUTED, List.of()); }

    private static PolicySnapshot snapshot(FormMode mode, List<SourceOverrides> overrides) {
        var content = new ContentPolicy(REVISION, mode == FormMode.PROGRESSIVE ? 4 : 1, mode,
                SectionMode.IMPLICIT_FLAT, CaseMode.NOT_CONFIGURED);
        var metrics = new SimpleMeterRegistry();
        try {
            var resolver = new AttemptPolicyResolverImpl(new AttemptPresetServiceImpl(), metrics);
            return new PolicySnapshot(SNAPSHOT, resolver.resolve(new PolicyResolutionRequest(1, 1, "SHA-256",
                    BuiltInPracticePreset.REFERENCE, content, overrides)));
        } finally { metrics.close(); }
    }

    private static SourceOverrides author(AllowedChoices allowed, Choice... choices) {
        return new SourceOverrides(OverrideSource.AUTHOR, 1, allowed, List.of(choices));
    }

    private static QuizRevision revision(QuizRevision.Item... items) {
        return new QuizRevision(REVISION, QUIZ, AUTHOR, 1, "Practice", null, NOW, List.of(items));
    }

    private static QuizRevision.Item source(UUID item, int position, QuestionType type, UUID asset, String url) {
        var question = new QuestionRevision(id(item + "-revision"), id(item + "-question"), 1, type, Difficulty.EASY,
                "Saved question", "{}", null, null, url, asset, NOW, List.of());
        return new QuizRevision.Item(item, position, question);
    }

    private static byte[] encode(Manifest manifest) {
        var stream = new ByteArrayOutputStream();
        assertThat(OfflineManifestJson.write(manifest, LIMITS, stream)).isEqualTo(stream.size());
        return stream.toByteArray();
    }

    private static Set<String> fields(JsonNode node) {
        var names = new HashSet<String>();
        node.fieldNames().forEachRemaining(names::add);
        return names;
    }

    private static Queue queue(QueuedCommand... commands) { return new Queue(1, PACKAGE_ID, List.of(commands), 500); }

    private static QueuedCommand command(Type type, long sequence, long expectedVersion, UUID item, int bytes) {
        return new QueuedCommand(1, sequence, id(type + "-" + sequence), type, item, expectedVersion, bytes);
    }

    private static OnlineState current(long version, long sequence, CommandIdentity identity) {
        return new OnlineState(true, false, SUBJECT, FORM, 1, lifecycle(version, Execution.IN_PROGRESS), sequence,
                identity, Optional.empty(), null);
    }

    private static OnlineState submitReplay(LifecycleState lifecycle, Acknowledgement acknowledgement) {
        return new OnlineState(true, false, SUBJECT, FORM, 1, lifecycle, 2, CommandIdentity.VERIFIED_IDENTICAL,
                Optional.empty(), acknowledgement);
    }

    private static Acknowledgement submitAcknowledgement(UUID attempt, long version) {
        return new Acknowledgement(1, attempt, id("submission"), version);
    }

    private static LifecycleState lifecycle(long version, Execution execution) {
        var started = NOW.minusSeconds(10);
        var submitted = execution == Execution.SUBMITTED ? NOW : null;
        var answers = execution == Execution.SUBMITTED ? AnswerCollection.COMPLETE : AnswerCollection.NOT_STARTED;
        return new LifecycleState(ATTEMPT, version, new State(1, execution, answers), started, NOW, started, submitted);
    }

    private static void assertDecision(Manifest manifest, Queue queue, OnlineState state, Instant now, Outcome outcome,
                                       ResyncReason reason) {
        var decision = OfflineReplayContract.decide(manifest, queue, 0, state, now);
        assertThat(decision.outcome()).isEqualTo(outcome);
        assertThat(decision.reason()).isEqualTo(reason);
    }

    private static void rejected(Runnable action, OfflineContractException.Reason reason) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(OfflineContractException.class, failure -> {
            assertThat(failure.reason()).isEqualTo(reason);
            assertThat(failure).hasMessage(reason.name()).hasNoCause();
        });
    }

    private static UUID id(String value) { return UUID.nameUUIDFromBytes(value.getBytes(StandardCharsets.UTF_8)); }
}
