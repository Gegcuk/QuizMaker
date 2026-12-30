package uk.gegc.quizmaker.features.attempt.application;

import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import uk.gegc.quizmaker.features.attempt.application.GuestRetentionService.*;
import uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestAccess.Resource;

/** Independent, authenticated installation evidence. Never fetch remote evidence inside a transaction. */
public interface GuestRestoreControl {
    /**
     * Pin the exact owner, installation, membership and recovery state through commit. Take a shared
     * lock for guest use and an exclusive lock for maintenance. Only a positively identified live
     * publication has an empty window. Uncertain coverage or conflicting preservation must deny use.
     */
    State lock(Resource resource, boolean exclusive);

    /** Authenticate the complete ordered history, including a positive absence proof for missing snapshot rows. */
    Step step(Window window, long position);

    /**
     * Independently authenticated, write-once state changes between this snapshot and removal.
     * Bind each fact to this exact history, publication, source ID and version. Include transitions
     * already replayed in this window as well as those still ahead. Omit facts present in the snapshot.
     * An adapter without this evidence can replay only exact source matches.
     */
    default Map<Event, Instant> transitions(Window window, Removal removal) { return Map.of(); }

    /**
     * Compare the complete post-replay inventory to independent committed evidence, including consumption,
     * rotated credentials, retained security records, binding references, denial keys and preserved results.
     * Missing issuance or unsupported changes need separate recovery before this may return true.
     */
    boolean verifyRemaining(Window window);

    record State(Scope scope, Optional<Window> window) { }
    record Window(Scope scope, UUID restoreId, UUID snapshotId, UUID lineageId, UUID evidenceId, long steps) {
        @Override public String toString() { return "GuestRestoreWindow[redacted]"; }
    }
    sealed interface Step permits Removal, Security {
        UUID evidenceId();
        long position();
        Scope scope();
    }
    /** Snapshot source can precede a later revocation. Absence must be verified independently. */
    record Removal(UUID evidenceId, long position, Scope scope, Change change, Optional<Source> snapshot) implements Step {
        @Override public String toString() { return "GuestRemovalStep[redacted]"; }
    }
    /** One retained event from the original operation. Never contains credential material. */
    record Security(UUID evidenceId, long position, Scope scope, UUID eventId, UUID sourceId,
                    Event kind, Instant at) implements Step {
        @Override public String toString() { return "GuestSecurityStep[redacted]"; }
    }
}
