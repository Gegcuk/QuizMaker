package uk.gegc.quizmaker.features.result.application;

import java.util.UUID;
import uk.gegc.quizmaker.features.result.domain.model.ResultRelease;

/** Internal authenticated command. A participating acknowledgement is provisional until caller commit. */
public interface ManualResultReleaseService {
    Acknowledgement release(Command command);

    /** The immutable result ID is the expected version. Scope and release categories are server-owned. */
    record Command(UUID submissionId, UUID expectedResultId, UUID commandId) {
        @Override public String toString() { return "ManualReleaseCommand[redacted]"; }
    }

    record Acknowledgement(ResultRelease release, boolean replayed) { }
}
