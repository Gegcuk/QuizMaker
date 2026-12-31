package uk.gegc.quizmaker.features.tag.domain.model;

import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

public record TopicTag(UUID id, Scope scope, String name, long version, boolean retired) {
    public static final int MAX_TOPICS = 50;
    public enum Kind { PERSONAL_AUTHOR, ORGANIZATION, GROUP }
    public enum Action { USE, CREATE, RENAME, RETIRE }

    public record Scope(Kind kind, UUID id) {
        public Scope {
            Objects.requireNonNull(kind);
            Objects.requireNonNull(id);
        }

        public static Scope requested(Kind kind, UUID scopeId, UUID actor) {
            if (kind == null || (kind == Kind.PERSONAL_AUTHOR) != (scopeId == null)) throw new Failure(Error.INVALID);
            return new Scope(kind, scopeId == null ? actor : scopeId);
        }

        @Override public String toString() { return "Scope[" + kind + "]"; }
    }

    public record Reference(UUID id, Scope scope) {
        @Override public String toString() { return "TopicReference[redacted]"; }
    }

    public static String displayName(String value) {
        if (value == null || value.isBlank() || value.length() > 50
                || value.codePoints().anyMatch(c -> Character.isISOControl(c) || Character.getType(c) == Character.SURROGATE))
            throw new Failure(Error.INVALID);
        return value.strip();
    }

    public static String key(String name) { return displayName(name).toLowerCase(Locale.ROOT); }

    public static List<String> prefixKeys(String prefix) {
        if (prefix == null || prefix.isEmpty()) return List.of();
        var display = displayName(prefix);
        var complete = display.toLowerCase(Locale.ROOT);
        // ROOT lowercases Greek capital sigma differently at a word boundary (ΟΣ vs ΟΣΑ).
        // Preserve existing identity keys and search both possible continuations of the prefix.
        var continued = (display + "a").toLowerCase(Locale.ROOT);
        var inside = continued.substring(0, continued.length() - 1);
        return complete.equals(inside) ? List.of(complete) : List.of(complete, inside);
    }

    public static Set<UUID> ids(List<UUID> input) {
        if (input == null || input.size() > MAX_TOPICS || input.stream().anyMatch(Objects::isNull)
                || Set.copyOf(input).size() != input.size()) throw new Failure(Error.INVALID);
        return Set.copyOf(input);
    }

    public enum Error { INVALID, UNAUTHENTICATED, UNAVAILABLE, CONFLICT, OFFLINE }
    public static final class Failure extends RuntimeException {
        private final Error error;
        public Failure(Error error) {
            super(error.name(), null, false, true);
            this.error = error;
        }
        public Error error() { return error; }
    }

    @Override public String toString() { return "TopicTag[redacted]"; }
}
