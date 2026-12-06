package uk.gegc.quizmaker.features.attempt.application.offline;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import uk.gegc.quizmaker.features.attempt.application.ResponseBatchAcceptanceService;
import uk.gegc.quizmaker.features.attempt.domain.model.command.AttemptCommands.Type;
import uk.gegc.quizmaker.features.attempt.domain.model.lifecycle.AttemptLifecycle.CommandIdentity;
import uk.gegc.quizmaker.features.attempt.domain.model.lifecycle.AttemptLifecycle.Execution;
import uk.gegc.quizmaker.features.attempt.domain.model.lifecycle.LifecycleState;
import uk.gegc.quizmaker.features.attempt.domain.model.receipt.CommandReceipt.Acknowledgement;

import static uk.gegc.quizmaker.features.attempt.application.offline.OfflineContractException.Reason.*;
import static uk.gegc.quizmaker.features.attempt.application.offline.OfflineContractException.require;
import static uk.gegc.quizmaker.features.attempt.application.offline.OfflinePackageContract.VERSION;

/** D20: validates envelopes and routes decisions. The ordinary handlers own all side effects. */
public final class OfflineReplayContract {
    private OfflineReplayContract() { }

    public enum Outcome { FORWARD, RETURN_RECEIPT, RESYNC }
    public enum ResyncReason { UNAVAILABLE, EXPIRED, CONFLICT, SEQUENCE_GAP, STALE_STATE }

    /**
     * The future transport binds these fields to the original typed online command and measures
     * its textual response in UTF-8 server-side. No command payload is copied into a receipt.
     */
    public record QueuedCommand(int version, long sequence, UUID commandId, Type type, UUID formItemId,
                                long expectedStateVersion, int textBytes) {
        @Override public String toString() { return "OfflineQueuedCommand[redacted]"; }
    }

    public record Queue(int version, UUID packageId, List<QueuedCommand> commands, long bodyBytes) {
        public Queue {
            require(version == VERSION, UNSUPPORTED_VERSION);
            require(packageId != null && commands != null && !commands.isEmpty() && bodyBytes > 0, INVALID);
            require(bodyBytes <= ResponseBatchAcceptanceService.MAX_BODY_BYTES
                    && commands.size() <= ResponseBatchAcceptanceService.MAX_ITEMS, LIMIT);
            var snapshot = new ArrayList<>(commands);
            require(!snapshot.isEmpty(), INVALID);
            require(snapshot.size() <= ResponseBatchAcceptanceService.MAX_ITEMS, LIMIT);
            var seen = new HashSet<UUID>();
            QueuedCommand previous = null;
            for (var command : snapshot) {
                validateCommand(command);
                require(seen.add(command.commandId()), INVALID);
                if (previous != null) {
                    require(previous.type() != Type.SUBMIT_ATTEMPT, INVALID);
                    require(command.sequence() == previous.sequence() + 1, SEQUENCE_GAP);
                }
                previous = command;
            }
            commands = List.copyOf(snapshot);
        }

        @Override public String toString() { return "OfflineQueue[commandCount=" + commands.size() + "]"; }
    }

    public record Cursor(long nextSequence, long stateVersion) {
        public Cursor {
            require(nextSequence > 0 && stateVersion >= 0, INVALID);
        }
    }

    /**
     * Current server facts after reauthorization. For an identical final submit, submitAcknowledgement
     * comes from the durable receipt for this exact command, attempt and offline sequence.
     * It is absent for other commands or when the authoritative acknowledgement is unavailable.
     */
    public record OnlineState(boolean authorized, boolean revoked, UUID subjectId, UUID formId,
                              int formSchemaVersion, LifecycleState lifecycle, long nextSequence,
                              CommandIdentity identity, Optional<Instant> currentExpiry,
                              Acknowledgement submitAcknowledgement) {
        @Override public String toString() { return "OfflineOnlineState[redacted]"; }
    }

    /** Receipts and cursors are references only. No response data, protected fields or authority. */
    public record Decision(Outcome outcome, ResyncReason reason, Cursor cursor) { }

    /**
     * Use a manifest from the verified package store. Resolve receipt identity against the
     * complete original online command and its sequence; reuse the actual durable receipt.
     * Evaluate only after validating the full queue, under the consuming command boundary.
     * The ordinary handler still checks exact form-item membership, payload and allowed actions.
     */
    public static Decision decide(OfflinePackageContract.Manifest manifest, Queue queue, int commandIndex,
                                  OnlineState current, Instant receivedAt) {
        require(manifest != null && queue != null && commandIndex >= 0
                && commandIndex < queue.commands().size() && receivedAt != null, INVALID);
        var command = queue.commands().get(commandIndex);
        return decide(manifest.header(), manifest.commandTypes().contains(command.type()), queue.packageId(),
                command, current, receivedAt);
    }

    public static Decision decide(OfflinePackageContract.Header header, boolean typeAllowed, UUID packageId,
                                  QueuedCommand command, OnlineState current, Instant receivedAt) {
        var decision = decideSequence(header, typeAllowed, packageId, command, current, receivedAt);
        if (decision.outcome() == Outcome.RETURN_RECEIPT && command.type() == Type.SUBMIT_ATTEMPT) {
            var acknowledgement = current.submitAcknowledgement();
            if (acknowledgement == null || !matchesSubmittedVersion(command, current.lifecycle(),
                    acknowledgement.attemptId(), acknowledgement.stateVersion())) {
                return new Decision(Outcome.RESYNC, ResyncReason.STALE_STATE,
                        new Cursor(current.nextSequence(), current.lifecycle().rowVersion()));
            }
        }
        return decision;
    }

    /** Checks the queue binding before asking the canonical handler to verify the actual receipt. */
    public static Decision decideSequence(OfflinePackageContract.Header header, boolean typeAllowed, UUID packageId,
                                          QueuedCommand command, OnlineState current, Instant receivedAt) {
        if (!header.packageId().equals(packageId) || !sameScope(header, current)
                || receivedAt.isBefore(header.issuedAt())) {
            return new Decision(Outcome.RESYNC, ResyncReason.UNAVAILABLE, null);
        }
        if (!receivedAt.isBefore(header.expiresAt())
                || current.currentExpiry().filter(expiry -> !receivedAt.isBefore(expiry)).isPresent()) {
            return new Decision(Outcome.RESYNC, ResyncReason.EXPIRED, null);
        }

        var cursor = new Cursor(current.nextSequence(), current.lifecycle().rowVersion());
        if (!typeAllowed || current.identity() == CommandIdentity.CONFLICTING) {
            return new Decision(Outcome.RESYNC, ResyncReason.CONFLICT, cursor);
        }
        if (cursor.stateVersion() < header.issuedStateVersion()) {
            return new Decision(Outcome.RESYNC, ResyncReason.STALE_STATE, cursor);
        }
        if (current.identity() == CommandIdentity.VERIFIED_IDENTICAL && command.sequence() < cursor.nextSequence()) {
            return new Decision(Outcome.RETURN_RECEIPT, null, null);
        }
        if (current.identity() != CommandIdentity.FRESH || command.sequence() < cursor.nextSequence()) {
            return new Decision(Outcome.RESYNC, ResyncReason.CONFLICT, cursor);
        }
        if (command.sequence() > cursor.nextSequence()) {
            return new Decision(Outcome.RESYNC, ResyncReason.SEQUENCE_GAP, cursor);
        }
        if (current.lifecycle().state().execution() != Execution.IN_PROGRESS
                || command.expectedStateVersion() != cursor.stateVersion()) {
            return new Decision(Outcome.RESYNC, ResyncReason.STALE_STATE, cursor);
        }
        return new Decision(Outcome.FORWARD, null, null);
    }

    /** The online submit handler must first verify that the durable receipt represents voluntary submission. */
    public static boolean matchesSubmittedVersion(QueuedCommand command, LifecycleState lifecycle,
                                                  UUID attemptId, long receiptVersion) {
        return lifecycle.state().terminal() && lifecycle.attemptId().equals(attemptId)
                && receiptVersion == lifecycle.rowVersion() && receiptVersion - 1 == command.expectedStateVersion();
    }

    private static boolean sameScope(OfflinePackageContract.Header header, OnlineState current) {
        return current != null && current.authorized() && !current.revoked()
                && header.subjectId().equals(current.subjectId()) && header.formId().equals(current.formId())
                && header.formSchemaVersion() == current.formSchemaVersion() && current.lifecycle() != null
                && header.attemptId().equals(current.lifecycle().attemptId()) && current.nextSequence() > 0
                && current.identity() != null && current.currentExpiry() != null;
    }

    private static void validateCommand(QueuedCommand command) {
        require(command != null, INVALID);
        require(command.version() == VERSION, UNSUPPORTED_VERSION);
        require(command.commandId() != null && command.type() != null && command.expectedStateVersion() >= 0
                && command.sequence() > 0 && command.sequence() < Long.MAX_VALUE && command.textBytes() >= 0, INVALID);
        require(command.textBytes() <= ResponseBatchAcceptanceService.MAX_TEXT_BYTES, LIMIT);
        switch (command.type()) {
            case SAVE_DRAFT, SUBMIT_ANSWER -> require(command.formItemId() != null, INVALID);
            case DELETE_DRAFT -> require(command.formItemId() != null && command.textBytes() == 0, INVALID);
            case SUBMIT_ATTEMPT -> require(command.formItemId() == null && command.textBytes() == 0, INVALID);
            default -> throw new OfflineContractException(INVALID);
        }
    }
}
