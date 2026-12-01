package uk.gegc.quizmaker.features.attempt.infra.policy;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import uk.gegc.quizmaker.features.attempt.application.SectionExecutionPolicyService.Settings;
import uk.gegc.quizmaker.features.attempt.domain.model.receipt.CommandReceipt;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.SectionPolicyResolution;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.SectionPolicyResolution.DisableBreak;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.SectionPolicyResolution.GlobalPolicy;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.SectionPolicyResolution.LimitBreak;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.SectionPolicyResolution.ResolvedSection;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.SectionPolicyResolution.SectionOverride;
import uk.gegc.quizmaker.features.attempt.domain.model.section.SectionExecutionPolicy;
import uk.gegc.quizmaker.features.attempt.domain.model.section.SectionExecutionPolicy.CompletionMode;
import uk.gegc.quizmaker.features.attempt.domain.model.section.SectionExecutionPolicyException;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

import static uk.gegc.quizmaker.features.attempt.domain.model.section.SectionExecutionPolicy.VERSION;
import static uk.gegc.quizmaker.features.attempt.domain.model.section.SectionExecutionPolicyException.Reason.*;
import static uk.gegc.quizmaker.features.attempt.domain.model.section.SectionExecutionPolicyException.require;

/** Section publication hashes the complete policy metadata. The #553 resolution hash is separate. */
public final class SectionExecutionPolicyFormat {
    private final JsonMapper json = JsonMapper.builder()
            .addModule(new JavaTimeModule())
            .addModule(NavigationPolicyJson.module()).addModule(SelectionPolicyJson.module())
            .addModule(AttemptLimitPolicyJson.module()).addModule(TimingPolicyJson.module())
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES,
                    DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES, DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES,
                    DeserializationFeature.FAIL_ON_NUMBERS_FOR_ENUMS)
            .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
            .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
            .disable(SerializationFeature.WRITE_DURATIONS_AS_TIMESTAMPS)
            .enable(MapperFeature.SORT_PROPERTIES_ALPHABETICALLY)
            .build();

    public String commandHash(UUID revisionId, Settings settings) {
        require(settings.version() == VERSION, UNSUPPORTED_VERSION);
        var overrides = settings.overrides().stream().map(CommandOverride::from)
                .sorted(Comparator.comparing(CommandOverride::sectionId)).toList();
        return digest(write(new CommandInput(settings.version(), revisionId, settings.global(), settings.completionMode(), overrides)));
    }

    public Encoded encode(SectionExecutionPolicy policy) {
        var resolution = policy.resolution();
        var envelope = new Envelope(VERSION, resolution.version(), resolution.revisionId(),
                resolution.revisionVersion(), resolution.global(), policy.completionMode(), resolution.sections());
        String canonical = write(envelope);
        return new Encoded(canonical, digest(canonical));
    }

    public SectionExecutionPolicy decode(int version, String canonical, String hash) {
        require(version == VERSION, UNSUPPORTED_VERSION);
        require(canonical != null && digest(canonical).equals(hash), CORRUPT_POLICY);
        try {
            var envelope = json.readValue(canonical, Envelope.class);
            require(envelope != null, CORRUPT_POLICY);
            require(envelope.version() == VERSION && envelope.resolutionVersion() == SectionPolicyResolution.VERSION,
                    UNSUPPORTED_VERSION);
            var resolution = SectionPolicyResolution.capture(envelope.revisionId(), envelope.revisionVersion(),
                    envelope.global(), envelope.sections());
            var policy = new SectionExecutionPolicy(resolution, envelope.completionMode());
            require(canonical.equals(write(envelope)), CORRUPT_POLICY);
            return policy;
        } catch (SectionExecutionPolicyException rejected) {
            if (rejected.reason() == UNSUPPORTED_VERSION) throw rejected;
            throw new SectionExecutionPolicyException(CORRUPT_POLICY);
        } catch (JsonProcessingException | RuntimeException invalid) {
            throw new SectionExecutionPolicyException(CORRUPT_POLICY);
        }
    }

    private String write(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (JsonProcessingException invalid) {
            throw new SectionExecutionPolicyException(INVALID_POLICY);
        }
    }

    private static String digest(String value) {
        return HexFormat.of().formatHex(CommandReceipt.sha256().digest(value.getBytes(StandardCharsets.UTF_8)));
    }

    public record Encoded(String canonical, String hash) {
        @Override public String toString() { return "EncodedSectionExecutionPolicy[redacted]"; }
    }

    private record Envelope(int version, int resolutionVersion, UUID revisionId, int revisionVersion,
                            GlobalPolicy global, CompletionMode completionMode, List<ResolvedSection> sections) {}

    private record CommandInput(int version, UUID revisionId, GlobalPolicy global,
                                CompletionMode completionMode, List<CommandOverride> overrides) {}

    private record CommandOverride(UUID sectionId, Duration duration, boolean disableBreak, Duration breakLimit,
                                   Boolean requireAllAnswers) {
        private static CommandOverride from(SectionOverride override) {
            require(override.sectionId() != null, INVALID_POLICY);
            var limit = override.breakBeforeSection() instanceof LimitBreak value ? value.maximum() : null;
            require(!(override.breakBeforeSection() instanceof LimitBreak) || limit != null, INVALID_POLICY);
            return new CommandOverride(override.sectionId(), override.duration(),
                    override.breakBeforeSection() instanceof DisableBreak, limit, override.requireAllAnswers());
        }
    }
}
