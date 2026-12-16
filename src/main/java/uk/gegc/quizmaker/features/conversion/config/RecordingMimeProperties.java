package uk.gegc.quizmaker.features.conversion.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import uk.gegc.quizmaker.features.conversion.application.PreparedAudioSource.Format;

import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Source container types for recording ingestion. A match still requires independent
 * inspection of the actual container, codec and audio track before transcription.
 */
@ConfigurationProperties(prefix = "quizmaker.ingestion.recording.mime", ignoreUnknownFields = false)
public record RecordingMimeProperties(Set<String> allowedTypes) {

    // A declared audio/mp4 alone cannot distinguish an M4A file from an audio-only MP4.
    private static final Map<String, Set<Format>> FORMATS = Map.of(
            "audio/mpeg", Set.of(Format.MP3),
            "audio/mp4", Set.of(Format.M4A, Format.MP4),
            "audio/wav", Set.of(Format.WAV),
            "video/mp4", Set.of(Format.MP4),
            "audio/webm", Set.of(Format.WEBM),
            "video/webm", Set.of(Format.WEBM));

    public RecordingMimeProperties {
        if (allowedTypes == null) {
            allowedTypes = FORMATS.keySet();
        } else {
            Set<String> normalized = new HashSet<>();
            for (String type : allowedTypes) {
                String canonical = normalize(type);
                if (!FORMATS.containsKey(canonical)) {
                    throw new IllegalArgumentException(
                            "quizmaker.ingestion.recording.mime.allowed-types requires supported, exact MIME types");
                }
                normalized.add(canonical);
            }
            if (normalized.isEmpty()) {
                throw new IllegalArgumentException("quizmaker.ingestion.recording.mime.allowed-types cannot be empty");
            }
            allowedTypes = Set.copyOf(normalized);
        }
    }

    /** Only a declaration. The inspector must independently verify the staged bytes. */
    public static Format declaredFormat(String filename) {
        if (filename == null || filename.indexOf('\0') >= 0) {
            return null;
        }
        String name = filename.strip().toLowerCase(Locale.ROOT);
        for (Format format : Format.values()) {
            if (name.endsWith("." + format.name().toLowerCase(Locale.ROOT))) {
                return format;
            }
        }
        return null;
    }

    /** Check a specific format and bare MIME type without guessing a format from the type. */
    public boolean allows(Format format, String mimeType) {
        String canonical = normalize(mimeType);
        return format != null && allowedTypes.contains(canonical) && FORMATS.get(canonical).contains(format);
    }

    private static String normalize(String type) {
        return type == null ? "" : type.strip().toLowerCase(Locale.ROOT);
    }
}
