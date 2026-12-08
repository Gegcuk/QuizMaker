package uk.gegc.quizmaker.features.live.application.impl;

import uk.gegc.quizmaker.features.live.domain.model.LiveStanding;
import uk.gegc.quizmaker.features.live.domain.model.LiveStandingsException;
import uk.gegc.quizmaker.features.live.domain.repository.LiveStandingsRepository.Member;
import uk.gegc.quizmaker.features.live.domain.repository.LiveStandingsRepository.Response;
import uk.gegc.quizmaker.features.live.domain.repository.LiveStandingsRepository.Round;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.function.Predicate;

import static uk.gegc.quizmaker.features.live.application.LiveStandingsService.MAX_PARTICIPANTS;
import static uk.gegc.quizmaker.features.live.domain.model.LiveStandingsException.Reason.UNAVAILABLE;

final class LiveStandingsProjection {
    private static final long SECOND = 1_000_000L;
    private static final Comparator<Total> RANKING = Comparator.comparingInt((Total total) -> total.points).reversed()
            .thenComparingLong(total -> total.time)
            .thenComparing(total -> total.completion, Comparator.nullsLast(Comparator.naturalOrder()))
            .thenComparing(total -> total.pseudonym);

    private LiveStandingsProjection() {}

    static List<LiveStanding> rank(UUID session, List<Member> members, List<Round> rounds, List<Response> responses, int through) {
        if (members.size() > MAX_PARTICIPANTS || through > rounds.size()) throw unavailable();
        var totals = new HashMap<UUID, Total>();
        long elapsedClosedWindows = 0;
        var closedWindows = new long[through + 1];
        for (int index = 0; index < through; index++) {
            var round = rounds.get(index);
            long duration = round.window().fullDurationMicros();
            if (round.number() != index + 1 || duration < 5 * SECOND || duration % SECOND != 0) throw unavailable();
            if (round.closedAt() != null) elapsedClosedWindows += duration;
            closedWindows[index + 1] = elapsedClosedWindows;
        }
        for (var member : members) {
            var total = new Total("Player " + digest("member:" + session + ":" + member.id()).substring(0, 20));
            int first = boundary(rounds, through, round -> round.window().openedAt().isBefore(member.admittedAt()));
            int end = member.endedAt() == null ? through
                    : boundary(rounds, through, round -> closedDuringMembership(member, round));
            total.time = closedWindows[Math.max(first, end)] - closedWindows[first];
            total.visible = first < end;
            totals.put(member.id(), total);
        }
        var membership = new HashMap<UUID, Member>();
        members.forEach(member -> membership.put(member.id(), member));
        for (var response : responses) {
            if (response.round() > through) continue;
            var member = membership.get(response.member());
            if (member == null || response.round() < 1) throw unavailable();
            var round = rounds.get(response.round() - 1);
            var total = totals.get(response.member());
            apply(total, member, round, response);
        }
        var sorted = totals.values().stream().filter(total -> total.visible).sorted(RANKING).toList();
        var result = new ArrayList<LiveStanding>(sorted.size());
        for (int index = 0; index < sorted.size(); index++) {
            var total = sorted.get(index);
            result.add(new LiveStanding(index + 1, total.pseudonym, total.points, total.time));
        }
        return List.copyOf(result);
    }

    private static void apply(Total total, Member member, Round round, Response response) {
        var accepted = response.acceptedAt();
        var window = round.window();
        // The Live writer serialized acceptance against close and removal. Later clock samples
        // can regress while the captured opening and deadline still validate the accepted response.
        if (response.roundVersion() != round.version() || member.admittedAt().isAfter(window.openedAt())
                || accepted.isBefore(window.openedAt()) || !accepted.isBefore(window.deadline())) throw unavailable();
        long full = window.fullDurationMicros();
        long elapsed = Duration.between(window.openedAt(), accepted).toNanos() / 1_000;
        long defaultTime = closedDuringMembership(member, round) ? full : 0;
        var fact = response.score();
        if (fact == null) {
            total.time -= defaultTime;
            return;
        }
        if (fact.algorithm() != 1 || fact.configuration() != 1 || fact.possible() != 1
                || fact.points() < 0 || fact.points() > 1 || fact.fullWindow() != full
                || fact.tieMicros() != (fact.points() == 0 ? full : elapsed)) throw unavailable();
        Integer points = response.revision() == null ? Integer.valueOf(fact.points()) : response.revision().points();
        if (points == null) return;
        total.visible = true;
        total.time += (points == 0 ? full : elapsed) - defaultTime;
        total.points += points;
        if (total.completion == null || accepted.isAfter(total.completion)) total.completion = accepted;
    }

    private static boolean closedDuringMembership(Member member, Round round) {
        if (round.closedAt() == null) return false;
        if (member.terminalRoundVersion() != null) {
            // The closing transition is the version immediately after this round's opening.
            return round.version() < member.terminalRoundVersion();
        }
        // A terminal receipt written before version capture retains its timestamp interpretation.
        return member.endedAt() == null || round.closedAt().isBefore(member.endedAt());
    }

    private static int boundary(List<Round> rounds, int through, Predicate<Round> beforeBoundary) {
        int low = 0;
        int high = through;
        while (low < high) {
            int middle = (low + high) >>> 1;
            if (beforeBoundary.test(rounds.get(middle))) low = middle + 1;
            else high = middle;
        }
        return low;
    }

    static String digest(String material) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(material.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException(failure);
        }
    }

    private static LiveStandingsException unavailable() {
        return new LiveStandingsException(UNAVAILABLE);
    }

    private static class Total {
        private final String pseudonym;
        private int points;
        private long time;
        private Instant completion;
        private boolean visible;

        private Total(String pseudonym) {
            this.pseudonym = pseudonym;
        }
    }
}
