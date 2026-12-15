package uk.gegc.quizmaker.features.conversion.application;

import uk.gegc.quizmaker.features.conversion.application.PreparedAudioSource.Format;
import uk.gegc.quizmaker.features.conversion.application.RecordingInspector.Failure;

import java.io.InputStream;
import java.time.Instant;
import java.util.List;

/** Audio ordinals in decoder order, independent of the absolute container stream index. */
public interface AudioTrackDiscovery {
    Result discover(Format format, String mime, Instant deadline, InputStream input);

    record Track(int stream, String language) {
        public Track {
            if (stream < 0 || language != null && !language.matches("[a-z]{2,3}")) {
                throw new IllegalArgumentException("Invalid audio track");
            }
        }
        @Override public String toString() { return "AudioTrack[redacted]"; }
    }

    record Result(List<Track> tracks, long bytes, Failure failure) {
        public Result {
            tracks = List.copyOf(tracks);
            if (failure == null && (bytes <= 0 || tracks.isEmpty())) throw new IllegalArgumentException();
            for (int i = 0; i < tracks.size(); i++) {
                if (tracks.get(i).stream() != i) throw new IllegalArgumentException();
            }
        }
        public static Result failed(Failure failure) { return new Result(List.of(), 0, failure); }
        @Override public String toString() { return "DiscoveredAudio[redacted]"; }
    }
}
