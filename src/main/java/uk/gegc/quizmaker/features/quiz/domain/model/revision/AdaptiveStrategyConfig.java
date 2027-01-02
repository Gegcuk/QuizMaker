package uk.gegc.quizmaker.features.quiz.domain.model.revision;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static uk.gegc.quizmaker.features.quiz.domain.model.revision.PublicationException.Reason.*;
import static uk.gegc.quizmaker.features.quiz.domain.model.revision.PublicationException.require;

/** The version fixes the evidence, stop, tie-resolution contract and reserve semantics together. */
public record AdaptiveStrategyConfig(int version, Requirement first, Requirement afterCorrect,
                                     Requirement afterIncorrect, List<UUID> excludedQuestionRevisionIds,
                                     Staircase staircase) {
    public static final int MIN = 5, MAX = 20, MASTERY = 8_000;

    public AdaptiveStrategyConfig {
        require(version == 1 || version == 2, UNSUPPORTED_VERSION);
        if (version == 1) {
            require(staircase == null && complete(first) && complete(afterCorrect) && complete(afterIncorrect), INVALID_CONTENT);
        } else {
            require(staircase != null && first == null && afterCorrect == null && afterIncorrect == null, INVALID_CONTENT);
        }
        require(excludedQuestionRevisionIds != null && excludedQuestionRevisionIds.stream().noneMatch(Objects::isNull)
                && new HashSet<>(excludedQuestionRevisionIds).size() == excludedQuestionRevisionIds.size(), INVALID_CONTENT);
        excludedQuestionRevisionIds = excludedQuestionRevisionIds.stream().sorted().toList();
    }

    private static boolean complete(Requirement rule) {
        return rule != null && rule.topicId != null && rule.difficulty != null;
    }

    public record Requirement(UUID topicId, Integer difficulty, List<Integer> reserves) {
        public Requirement {
            require((topicId != null || difficulty != null) && reserves != null && reserves.size() <= 4, INVALID_CONTENT);
            require(difficulty == null ? reserves.isEmpty() : difficulty >= 1 && difficulty <= 5, INVALID_CONTENT);
            require(reserves.stream().allMatch(g -> g != null && g >= 1 && g <= 5 && !g.equals(difficulty))
                    && new HashSet<>(reserves).size() == reserves.size(), INVALID_CONTENT);
            reserves = List.copyOf(reserves);
        }
        List<Integer> levels() { return Stream.concat(Stream.of(difficulty), reserves.stream()).toList(); }
        private String canonical() { return topicId + "/" + difficulty + "/" + reserves; }
        @Override public String toString() { return "AdaptiveRequirement[redacted]"; }
    }

    public record Stage(Requirement requirement, Integer correctToAdvance, Integer answerLimit, int points) {
        public Stage {
            require(requirement != null && points > 0 && (answerLimit == null || answerLimit > 0 && answerLimit <= MAX)
                    && (correctToAdvance == null || correctToAdvance > 0 && correctToAdvance <= limit(answerLimit)),
                    INVALID_CONTENT);
        }
        private static int limit(Integer value) { return value == null ? MAX : value; }
        int limit() { return limit(answerLimit); }
        private String canonical() {
            return requirement.canonical() + "/" + correctToAdvance + "/" + answerLimit + "/" + points;
        }
        @Override public String toString() { return "AdaptiveStage[redacted]"; }
    }

    public record Staircase(List<Stage> stages, Long passingPoints, Long stopAtPoints) {
        public Staircase {
            require(stages != null && !stages.isEmpty() && stages.size() <= MAX && stages.stream().noneMatch(Objects::isNull)
                    && (passingPoints == null || passingPoints > 0) && (stopAtPoints == null || stopAtPoints > 0), INVALID_CONTENT);
            stages = List.copyOf(stages);
            int earliest = 0;
            for (int i = 0; i < stages.size(); i++) {
                var advance = stages.get(i).correctToAdvance;
                require((advance == null) == (i == stages.size() - 1), INVALID_CONTENT);
                if (advance != null) earliest += advance;
            }
            require(earliest < MAX, INVALID_CONTENT);
            // Errors consume slots and never add points. Every attainable score is a prefix of the
            // same sequence of correct answers. Count the crossing answer before applying either stop.
            Progress best = Progress.START;
            while (!best.stopped) best = best.advance(stages.get(best.stage), stopAtPoints, true);
            require(passingPoints == null || best.points >= passingPoints, INVALID_CONTENT);
        }

        /** A score stop must first become valid on the final accepted answer of this prefix. */
        public boolean reachesScoreStop(List<Boolean> answers) {
            if (stopAtPoints == null) return false;
            var progress = progressThroughFirstStop(answers);
            return progress.answered == answers.size() && progress.points >= stopAtPoints;
        }

        public boolean canContinue(List<Boolean> answers) {
            return !progressThroughFirstStop(answers).stopped;
        }

        private Progress progressThroughFirstStop(List<Boolean> answers) {
            Progress progress = Progress.START;
            for (boolean hit : answers) {
                if (progress.stopped) break;
                progress = progress.advance(stages.get(progress.stage), stopAtPoints, hit);
            }
            return progress;
        }

        private String canonical() {
            return passingPoints + "|" + stopAtPoints + "|" + stages.stream()
                    .map(Stage::canonical).collect(Collectors.joining("|"));
        }
        @Override public String toString() { return "AdaptiveStaircase[redacted]"; }
    }

    /** Transient progress shared by the coverage proof and decision validation. */
    record Progress(int answered, int stage, int onStage, int correct, long points, boolean lastCorrect, boolean stopped) {
        static final Progress START = new Progress(0, 0, 0, 0, 0, false, false);

        Progress advance(Stage rule, Long stopAtPoints, boolean hit) {
            int next = answered + 1;
            int hits = correct + (hit ? 1 : 0);
            long score = points + (hit ? rule.points : 0);
            boolean promote = rule.correctToAdvance != null && hits == rule.correctToAdvance;
            boolean done = next == MAX || stopAtPoints != null && score >= stopAtPoints
                    || !promote && onStage + 1 == rule.limit();
            return new Progress(next, promote ? stage + 1 : stage, promote ? 0 : onStage + 1,
                    promote ? 0 : hits, score, false, done);
        }
    }

    /** Exact v1 threshold shared by the coverage proof and the attempt strategy. */
    public static boolean reachedMastery(int answered, int correct) {
        require(answered >= 0 && answered <= MAX && correct >= 0 && correct <= answered, INVALID_INPUT);
        return answered >= MIN && correct * 10_000 >= answered * MASTERY;
    }

    Progress advance(Progress p, boolean hit) {
        if (version == 2) return p.advance(staircase.stages.get(p.stage), staircase.stopAtPoints, hit);
        int answered = p.answered + 1;
        int correct = p.correct + (hit ? 1 : 0);
        boolean stop = answered == MAX || reachedMastery(answered, correct);
        return new Progress(answered, 0, 0, correct, 0, hit, stop);
    }

    Requirement required(Progress p) {
        if (version == 2) return staircase.stages.get(p.stage).requirement;
        if (p.answered == 0) return first;
        return p.lastCorrect ? afterCorrect : afterIncorrect;
    }

    List<Requirement> requirements() {
        return version == 1 ? List.of(first, afterCorrect, afterIncorrect)
                : staircase.stages.stream().map(Stage::requirement).toList();
    }

    public Set<UUID> topics() {
        return requirements().stream().map(Requirement::topicId).filter(Objects::nonNull).collect(Collectors.toSet());
    }

    /** Only typed, immutable metadata. Candidate order and transport JSON never enter the hash. */
    public String fingerprint(UUID revisionId) {
        require(revisionId != null, INVALID_INPUT);
        String policy = version == 1 ? MIN + "|" + MASTERY + "|" + first.canonical() + "|"
                + afterCorrect.canonical() + "|" + afterIncorrect.canonical() : staircase.canonical();
        String input = "adaptive-rules/v" + version + "|accepted-correctness/v1|strategy-ties/v1|ordered-reserves/v1|"
                + MAX + "|" + revisionId + "|" + policy + "|" + excludedQuestionRevisionIds;
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(input.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    @Override public String toString() { return "AdaptiveStrategyConfig[version=" + version + "]"; }
}
