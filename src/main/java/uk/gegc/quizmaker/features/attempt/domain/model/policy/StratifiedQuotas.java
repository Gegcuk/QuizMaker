package uk.gegc.quizmaker.features.attempt.domain.model.policy;

import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import static uk.gegc.quizmaker.features.attempt.domain.model.policy.PolicyValidationException.Reason.INVALID_VALUE;
import static uk.gegc.quizmaker.features.attempt.domain.model.policy.PolicyValues.require;
import static uk.gegc.quizmaker.features.attempt.domain.model.policy.PolicyValues.strategyVersion;

/** Versioned shares for an exact-size form with explicit composition equivalence. */
public record StratifiedQuotas(int version, UUID equivalenceGroupId, List<Share> shares) {
    public static final int BASIS_POINTS = 10_000;
    private static final Comparator<Bucket> BUCKET_ORDER = Comparator
            .comparing(Bucket::topicId, Comparator.nullsFirst(Comparator.comparing(UUID::toString)))
            .thenComparing(Bucket::difficulty, Comparator.nullsFirst(Comparator.naturalOrder()));

    public StratifiedQuotas {
        strategyVersion(version);
        require(equivalenceGroupId != null && shares != null && !shares.isEmpty()
                && shares.stream().allMatch(Objects::nonNull), INVALID_VALUE);
        var first = shares.get(0).bucket();
        var buckets = new HashSet<Bucket>();
        long total = 0;
        for (var share : shares) {
            var bucket = share.bucket();
            require((bucket.topicId() == null) == (first.topicId() == null)
                    && (bucket.difficulty() == null) == (first.difficulty() == null)
                    && buckets.add(bucket), INVALID_VALUE);
            total += share.basisPoints();
        }
        require(total == BASIS_POINTS, INVALID_VALUE);
        shares = shares.stream().sorted(Comparator.comparing(Share::bucket, BUCKET_ORDER)).toList();
    }

    public boolean topicAware() { return shares.get(0).bucket().topicId() != null; }

    /** One policy uses topic, difficulty, or joint topic-and-difficulty buckets. */
    public record Bucket(UUID topicId, Integer difficulty) {
        public Bucket {
            require(topicId != null || difficulty != null, INVALID_VALUE);
            require(difficulty == null || difficulty >= 1 && difficulty <= 5, INVALID_VALUE);
        }

        public boolean accepts(Integer grade, Set<UUID> topics) {
            return (topicId == null || topics.contains(topicId)) && (difficulty == null || difficulty.equals(grade));
        }

        @Override public String toString() { return "StratifiedBucket[redacted]"; }
    }

    public record Share(Bucket bucket, int basisPoints) {
        public Share {
            require(bucket != null && basisPoints > 0 && basisPoints <= BASIS_POINTS, INVALID_VALUE);
        }
    }

    @Override public String toString() { return "StratifiedQuotas[version=" + version + "]"; }
}
