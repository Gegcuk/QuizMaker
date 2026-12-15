package uk.gegc.quizmaker.features.recording.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties(prefix = "quizmaker.recordings.admission", ignoreUnknownFields = false)
public record RecordingAdmissionProperties(@DefaultValue("3") int maxUnconfirmed) {
    public RecordingAdmissionProperties {
        if (maxUnconfirmed < 1) throw new IllegalArgumentException("max-unconfirmed must be positive");
    }
}
