package uk.gegc.quizmaker.features.learning.domain.model;

import uk.gegc.quizmaker.features.question.domain.model.contract.ContractVersion;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;
import static uk.gegc.quizmaker.features.learning.domain.model.LearningFormException.Reason.*;
import static uk.gegc.quizmaker.features.learning.domain.model.LearningFormException.require;

/** Immutable metadata only. Session lifecycle, selection and schedule state are separate owners. */
public record LearningForm(UUID id, int version, UUID sessionId, LearningSession.Source source,
                           List<Item> items, Outcome outcome, int fingerprintVersion,
                           String fingerprint, Instant createdAt, UUID setId) {
    public enum Outcome { READY, EMPTY_COMPLETE }

    /** List order is delivery order; option IDs are immutable identities, never answer/source keys. */
    public record Item(UUID sourceItemId, UUID questionRevisionId, int questionSchemaVersion,
                       ContractVersion response, List<UUID> optionIds, LearningSession.Source publication, UUID sessionItemId) {
        public Item(UUID sourceItemId, UUID questionRevisionId, int questionSchemaVersion,
                    ContractVersion response, List<UUID> optionIds) {
            this(sourceItemId, questionRevisionId, questionSchemaVersion, response, optionIds, null, null);
        }

        public LearningSession.Source publicationOr(LearningSession.Source single) {
            return publication == null ? single : publication;
        }
        public UUID reference() { return sessionItemId == null ? sourceItemId : sessionItemId; }
        public Item {
            require(sourceItemId != null && questionRevisionId != null && response != null, INVALID_INPUT);
            require((publication == null) == (sessionItemId == null), INVALID_INPUT);
            require(questionSchemaVersion == 1, UNSUPPORTED_VERSION);
            require(optionIds != null && optionIds.stream().allMatch(Objects::nonNull)
                    && new HashSet<>(optionIds).size() == optionIds.size(), INVALID_INPUT);
            optionIds = List.copyOf(optionIds);
        }
        @Override public String toString() { return "LearningFormItem[redacted]"; }
    }

    public LearningForm(UUID id, int version, UUID sessionId, LearningSession.Source source,
                        List<Item> items, Outcome outcome, int fingerprintVersion, String fingerprint, Instant createdAt) {
        this(id, version, sessionId, source, items, outcome, fingerprintVersion, fingerprint, createdAt, null);
    }

    public LearningForm {
        int expectedVersion = setId == null ? 1 : 2;
        require(version == expectedVersion && fingerprintVersion == expectedVersion, UNSUPPORTED_VERSION);
        require(id != null && sessionId != null && (source == null) == (setId != null) && createdAt != null, CORRUPT);
        items = selection(items);
        require(items.stream().allMatch(item -> (item.publication() != null) == (setId != null)), CORRUPT);
        require(outcome == (items.isEmpty() ? Outcome.EMPTY_COMPLETE : Outcome.READY), CORRUPT);
        require(createdAt.equals(createdAt.truncatedTo(ChronoUnit.MICROS))
                && !createdAt.isBefore(Instant.parse("1000-01-01T00:00:00Z"))
                && createdAt.isBefore(Instant.parse("+10000-01-01T00:00:00Z")), CORRUPT);
        require(digest(id, sessionId, source, setId, items).equals(fingerprint), CORRUPT);
    }

    public static LearningForm create(UUID id, LearningSession session, List<Item> items, Instant at) {
        var selected = selection(items);
        int version = session.setId() == null ? 1 : 2;
        return new LearningForm(id, version, session.id(), session.source(), selected,
                selected.isEmpty() ? Outcome.EMPTY_COMPLETE : Outcome.READY, version,
                digest(id, session.id(), session.source(), session.setId(), selected), at, session.setId());
    }

    public static List<Item> presentationOrder(List<Item> dueOrder, boolean shuffle, Random random) {
        if (!shuffle) return List.copyOf(dueOrder);
        var ordered = new ArrayList<>(dueOrder);
        Collections.shuffle(ordered, random);
        return List.copyOf(ordered);
    }

    public static List<Item> selection(List<Item> items) {
        require(items != null, INVALID_INPUT);
        var identities = new HashSet<UUID>();
        for (var item : items) require(item != null && identities.add(item.reference()), INVALID_INPUT);
        return List.copyOf(items);
    }

    /** Length-delimited streaming metadata; never accepts text/content or rereads a document. */
    private static String digest(UUID id, UUID sessionId, LearningSession.Source source, UUID setId, List<Item> items) {
        try {
            var sha = MessageDigest.getInstance("SHA-256");
            try (var out = new DataOutputStream(new DigestOutputStream(OutputStream.nullOutputStream(), sha))) {
                out.writeInt(0x514d4c46);
                out.writeInt(setId == null ? 1 : 2); uuid(out, id); uuid(out, sessionId);
                if (setId == null) publication(out, source);
                else uuid(out, setId);
                out.writeInt(items.size());
                for (var item : items) {
                    if (setId != null) {
                        publication(out, item.publication());
                        uuid(out, item.reference());
                    }
                    uuid(out, item.sourceItemId()); uuid(out, item.questionRevisionId());
                    out.writeInt(item.questionSchemaVersion());
                    byte[] name = item.response().id().getBytes(StandardCharsets.US_ASCII);
                    out.writeInt(name.length); out.write(name); out.writeInt(item.response().version());
                    out.writeInt(item.optionIds().size());
                    for (var option : item.optionIds()) uuid(out, option);
                }
            }
            return HexFormat.of().formatHex(sha.digest());
        } catch (IOException | NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("Learning form fingerprint unavailable");
        }
    }
    private static void publication(DataOutputStream out, LearningSession.Source source) throws IOException {
        out.writeInt(source.version());
        uuid(out, source.quizId());
        uuid(out, source.quizRevisionId());
        out.writeInt(source.revisionSchemaVersion());
    }
    private static void uuid(DataOutputStream out, UUID value) throws IOException {
        out.writeLong(value.getMostSignificantBits()); out.writeLong(value.getLeastSignificantBits());
    }
    @Override public String toString() { return "LearningForm[version=" + version + ",outcome=" + outcome + "]"; }
}
