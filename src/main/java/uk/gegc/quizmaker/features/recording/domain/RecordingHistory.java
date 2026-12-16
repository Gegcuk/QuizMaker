package uk.gegc.quizmaker.features.recording.domain;

import uk.gegc.quizmaker.features.recording.application.RecordingAdmissionService.Rejected;
import uk.gegc.quizmaker.features.recording.application.RecordingInspectionService.State;
import uk.gegc.quizmaker.features.recording.application.RecordingLifecycleAuthority.Fact;
import uk.gegc.quizmaker.features.recording.application.RecordingRemovalJournal.Entry;
import uk.gegc.quizmaker.features.recording.application.RecordingRemovalJournal.Intent;
import uk.gegc.quizmaker.features.recording.application.RecordingRemovalJournal.Removal;
import uk.gegc.quizmaker.features.recording.application.RecordingRemovalJournal.Submission;
import uk.gegc.quizmaker.features.recording.application.RecordingRestoreContext.Window;
import uk.gegc.quizmaker.features.recording.domain.repository.RecordingInspectionRepository.Job;
import uk.gegc.quizmaker.features.recording.domain.repository.RecordingRecoveryRepository.Checkpoint;
import uk.gegc.quizmaker.features.recording.domain.repository.RecordingSourceRepository.Key;
import uk.gegc.quizmaker.features.recording.domain.repository.RecordingSourceRepository.Row;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import static uk.gegc.quizmaker.features.recording.application.RecordingAdmissionService.Failure.INVALID_EVIDENCE;
import static uk.gegc.quizmaker.features.recording.application.RecordingLifecycleAuthority.Outcome.*;

/** Reverse hash chain over bounded, fixed-grammar metadata. The independent window
 * authenticates the head. Each verified entry authenticates the next before any I/O. */
public final class RecordingHistory {
    public static final String END = "0".repeat(64);

    private RecordingHistory() {}

    public static String binding(Window window, UUID owner) {
        require(window.restoreId() != null && window.snapshot() != null && window.lineage() != null
                && window.scope() != null && owner.equals(window.owner()) && window.after() >= 0
                && window.through() >= window.after() && digest(window.root())
                && (window.through() == window.after()) == END.equals(window.root()));
        return hash(identity(window) + "|" + window.root());
    }

    public static boolean complete(Window window, Checkpoint checkpoint) {
        return checkpoint != null && binding(window, window.owner()).equals(checkpoint.binding())
                && checkpoint.position() == window.through() && END.equals(checkpoint.next());
    }

    public static Key verify(Window window, long position, String expected, Entry entry) {
        require(entry != null && entry.removal() != null && entry.copy() != null && digest(entry.nextDigest())
                && (position == window.through()) == END.equals(entry.nextDigest()));
        Removal removal = entry.removal();
        var intent = validate(removal.intent());
        Fact terminal = intent.terminal();
        var source = terminal.source();
        require(source.ownerId().equals(window.owner()) && source.scope().equals(window.scope())
                && removal.erasedAt() != null && !removal.erasedAt().isBefore(intent.startedAt()));
        validateSnapshot(entry, terminal);
        require(link(window, position, entry).equals(expected));
        return new Key(source.ownerId(), source.scope(), source.recordingId(), source.revisionId());
    }

    public static Submission submission(Row row, Job job) {
        require(row.receipt() != null && row.command() != null && row.digest() != null && row.digest().length == 32);
        return new Submission(row.command(), row.receipt().bytes(), HexFormat.of().formatHex(row.digest()),
                job == null ? null : job.media());
    }

    public static State inspectionState(Fact terminal) {
        return switch (terminal.outcome()) {
            case INVALID -> State.INVALID_SOURCE;
            case PENDING, FAILED -> State.EXPIRED;
            case CANCELLED, DELIVERED -> State.CLOSED;
            default -> throw new Rejected(INVALID_EVIDENCE);
        };
    }

    /** Only advance an older inspection. Never overwrite a contrary terminal result. */
    public static Job terminalInspection(Fact terminal, Job job) {
        if (job == null) return null;
        State expected = inspectionState(terminal);
        if (job.state() == State.INVALID_SOURCE || job.state() == State.EXPIRED || job.state() == State.CLOSED) {
            require(job.state() == expected && job.version() == terminal.version());
            return null;
        }
        require(job.version() < terminal.version());
        return new Job(job.media(), terminal.version(), expected, List.of(), null, null,
                job.commandVersion(), job.commandStream(), null, null);
    }

    public static Intent validate(Intent intent) {
        require(intent != null && intent.terminal() != null && intent.terminal().outcome() != null
                && intent.terminal().source() != null && intent.startedAt() != null);
        Fact terminal = intent.terminal();
        var source = terminal.source();
        var submission = intent.submission();
        require(submission != null && submission.command() != null && digest(submission.digest())
                && submission.bytes() > 0 && submission.bytes() <= 250_000_000L);
        // Read the original declaration grammar independently of the live installation allowlist.
        var media = submission.media();
        if (media != null) {
            require(media.format() != null && media.mime() != null && switch (media.format()) {
                case MP3 -> media.mime().equals("audio/mpeg");
                case WAV -> media.mime().equals("audio/wav");
                case M4A -> media.mime().equals("audio/mp4");
                case MP4 -> media.mime().equals("audio/mp4") || media.mime().equals("video/mp4");
                case WEBM -> media.mime().equals("audio/webm") || media.mime().equals("video/webm");
            });
        }
        require(intent.policy() == 1 && intent.protectionVersion() >= 0
                && !intent.startedAt().isBefore(source.uploadedAt())
                && terminal.schema() == 1 && terminal.version() >= 0 && !terminal.recoveryRequired()
                && (terminal.outcome() == DELIVERED) == (terminal.transcriptId() != null));
        require(switch (terminal.outcome()) {
            case CANCELLED, INVALID, DELIVERED -> true;
            case PENDING, FAILED -> !intent.startedAt().isBefore(source.uploadedAt().plusSeconds(86400));
            default -> false;
        });
        return intent;
    }

    private static void validateSnapshot(Entry entry, Fact terminal) {
        var source = terminal.source();
        Fact saved = entry.snapshotSource();
        require(saved == null ? entry.inspectionVersion() == null :
                source.equals(saved.source()) && saved.schema() == 1 && saved.version() >= 0
                        && saved.version() <= terminal.version()
                        && (saved.version() != terminal.version() || saved.equals(terminal))
                        && !saved.recoveryRequired() && saved.outcome() != null
                        && (saved.outcome() == DELIVERED) == (saved.transcriptId() != null)
                        && (entry.inspectionVersion() == null || entry.inspectionVersion() >= 0
                            && entry.inspectionVersion() <= saved.version())
                        && switch (saved.outcome()) {
                            case PENDING -> true;
                            case FAILED -> followsFailure(saved, terminal);
                            case RUNNING, UNKNOWN -> false;
                            default -> saved.outcome() == terminal.outcome()
                                    && Objects.equals(saved.transcriptId(), terminal.transcriptId());
                        });
    }

    private static boolean followsFailure(Fact saved, Fact terminal) {
        // The snapshot can predate a new confirmation. A different outcome requires
        // two strictly increasing versions, first RUNNING and then the final result.
        return switch (terminal.outcome()) {
            case FAILED -> true;
            case CANCELLED, INVALID, DELIVERED -> terminal.version() - saved.version() >= 2;
            default -> false;
        };
    }

    public static String link(Window window, long position, Entry entry) {
        var intent = entry.removal().intent();
        var submission = intent.submission();
        var media = submission.media();
        return hash(identity(window) + "|" + position + "|" + fact(intent.terminal()) + "|" + intent.policy()
                + "|" + submission.command() + "|" + submission.bytes() + "|" + submission.digest()
                + "|" + (media == null ? "none" : media.format() + "|" + media.mime())
                + "|" + intent.protectionVersion() + "|" + intent.startedAt() + "|" + entry.removal().erasedAt()
                + "|" + fact(entry.snapshotSource()) + "|" + entry.inspectionVersion() + "|" + entry.copy()
                + "|" + entry.nextDigest());
    }

    private static String identity(Window w) {
        return "recording-v2|" + w.restoreId() + "|" + w.snapshot() + "|" + w.lineage() + "|" + w.owner()
                + "|" + w.scope().installationId() + "|" + w.scope().organizationId() + "|" + w.after() + "|" + w.through();
    }

    private static String fact(Fact fact) {
        if (fact == null) return "absent";
        var source = fact.source();
        return fact.schema() + "|" + source.recordingId() + "|" + source.revisionId() + "|" + source.ownerId()
                + "|" + source.scope().installationId() + "|" + source.scope().organizationId() + "|" + source.uploadedAt()
                + "|" + fact.version() + "|" + fact.outcome() + "|" + fact.recoveryRequired() + "|" + fact.transcriptId();
    }

    private static String hash(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.US_ASCII)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static boolean digest(String value) {
        return value != null && value.matches("[a-f0-9]{64}");
    }

    public static void require(boolean valid) {
        if (!valid) throw new Rejected(INVALID_EVIDENCE);
    }
}
