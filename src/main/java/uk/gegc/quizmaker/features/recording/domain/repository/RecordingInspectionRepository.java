package uk.gegc.quizmaker.features.recording.domain.repository;

import uk.gegc.quizmaker.features.conversion.application.AudioTrackDiscovery.Track;
import uk.gegc.quizmaker.features.conversion.application.RecordingCaps.AudioDuration;
import uk.gegc.quizmaker.features.recording.application.RecordingInspectionService.Media;
import uk.gegc.quizmaker.features.recording.application.RecordingInspectionService.State;
import uk.gegc.quizmaker.features.recording.application.RecordingInspectionWorker.Cursor;
import uk.gegc.quizmaker.features.recording.domain.repository.RecordingSourceRepository.Key;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static uk.gegc.quizmaker.features.recording.application.RecordingInspectionService.State.*;

public interface RecordingInspectionRepository {
    void enqueue(UUID revision, Media media);
    Optional<Job> lock(UUID revision);
    void save(UUID revision, Job job);
    List<Candidate> due(Cursor after, Instant now, int limit);

    record Candidate(Key key, Cursor cursor) {}
    record Job(Media media, long version, State state, List<Track> tracks, Integer stream, AudioDuration duration,
               Long commandVersion, Integer commandStream, UUID claim, Instant until) {
        public Job {
            tracks = List.copyOf(tracks);
            if (version < 0 || (claim == null) != (until == null) || claim != null && state != INSPECTING
                    || (state == READY) != (duration != null)
                    || duration != null && (stream == null || duration.ticks() > 7200L * duration.ticksPerSecond())
                    || state == TRACK_SELECTION_REQUIRED && (stream != null || tracks.isEmpty())
                    || stream != null && tracks.stream().noneMatch(t -> stream == t.stream())
                    || tracks.stream().map(Track::stream).distinct().count() != tracks.size()) {
                throw new IllegalArgumentException("Invalid inspection evidence");
            }
        }

        public Job request(Integer choice) {
            return new Job(media, version + 1, INSPECTING, tracks, choice == null ? stream : choice,
                    null, version, choice, null, null);
        }

        public Job claim(UUID token, Instant deadline) {
            return new Job(media, version, state, tracks, stream, null, commandVersion, commandStream, token, deadline);
        }

        public Job finish(State result, List<Track> choices, Integer selected, AudioDuration measured) {
            return new Job(media, version + 1, result, choices, selected, measured,
                    commandVersion, commandStream, null, null);
        }

        @Override public String toString() { return "RecordingInspection[redacted]"; }
    }
}
