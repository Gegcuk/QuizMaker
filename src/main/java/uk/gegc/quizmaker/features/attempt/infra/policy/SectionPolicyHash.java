package uk.gegc.quizmaker.features.attempt.infra.policy;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonGenerator;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy.TimingPolicy;
import uk.gegc.quizmaker.features.attempt.domain.model.receipt.CommandReceipt;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.PolicyResolutionException;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.SectionPolicyResolution.GlobalPolicy;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.SectionPolicyResolution.ResolvedSection;

import java.io.IOException;
import java.io.OutputStream;
import java.security.DigestOutputStream;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

import static uk.gegc.quizmaker.features.attempt.domain.model.resolution.PolicyResolutionException.Reason.CANONICALIZATION_FAILED;
import static uk.gegc.quizmaker.features.attempt.domain.model.resolution.SectionPolicyResolution.VERSION;

/** Canonical v1 JSON/SHA-256 of section policy metadata. Each object's keys are written in lexical order. */
public final class SectionPolicyHash {
    private static final JsonFactory JSON = new JsonFactory();

    private SectionPolicyHash() {}

    public static String hash(UUID revisionId, int revisionVersion, GlobalPolicy global, List<ResolvedSection> sections) {
        var digest = CommandReceipt.sha256();
        try (var json = JSON.createGenerator(new DigestOutputStream(OutputStream.nullOutputStream(), digest))) {
            json.writeStartObject();
            writeGlobal(json, global);
            json.writeStringField("kind", "section-policy-resolution");
            json.writeStringField("revisionId", revisionId.toString());
            json.writeNumberField("revisionVersion", revisionVersion);
            json.writeArrayFieldStart("sections");
            for (var section : sections) {
                writeSection(json, section);
            }
            json.writeEndArray();
            json.writeNumberField("version", VERSION);
            json.writeEndObject();
        } catch (IOException failure) {
            throw new PolicyResolutionException(CANONICALIZATION_FAILED);
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private static void writeGlobal(JsonGenerator json, GlobalPolicy global) throws IOException {
        json.writeObjectFieldStart("global");
        writeDuration(json, "maximumBreak", global.maximumBreak());
        writeOverallTiming(json, global.overallTiming());
        json.writeBooleanField("requireAllAnswers", global.requireAllAnswers());
        writeDuration(json, "sectionDuration", global.sectionDuration());
        json.writeBooleanField("sectionTimersAllowed", global.sectionTimersAllowed());
        json.writeStringField("timeoutScope", global.timeoutScope().name());
        json.writeEndObject();
    }

    private static void writeSection(JsonGenerator json, ResolvedSection section) throws IOException {
        json.writeStartObject();
        writeDuration(json, "duration", section.duration());
        writeDuration(json, "maximumBreakBeforeSection", section.maximumBreakBeforeSection());
        json.writeObjectFieldStart("provenance");
        json.writeStringField("breakBeforeSection", section.provenance().breakBeforeSection().name());
        json.writeStringField("duration", section.provenance().duration().name());
        json.writeStringField("requireAllAnswers", section.provenance().requireAllAnswers().name());
        json.writeEndObject();
        json.writeBooleanField("requireAllAnswers", section.requireAllAnswersForSectionSubmission());
        json.writeStringField("sectionId", section.sectionId().toString());
        json.writeEndObject();
    }

    private static void writeOverallTiming(JsonGenerator json, TimingPolicy timing) throws IOException {
        json.writeObjectFieldStart("overallTiming");
        if (timing.overallDeadline() == null) {
            json.writeNullField("deadline");
        } else {
            json.writeStringField("deadline", timing.overallDeadline().toString());
        }
        writeDuration(json, "duration", timing.duration());
        json.writeStringField("mode", timing.mode().name());
        json.writeEndObject();
    }

    private static void writeDuration(JsonGenerator json, String field, Duration duration) throws IOException {
        if (duration == null) {
            json.writeNullField(field);
        } else {
            json.writeObjectFieldStart(field);
            json.writeNumberField("nanos", duration.getNano());
            json.writeNumberField("seconds", duration.getSeconds());
            json.writeEndObject();
        }
    }
}
