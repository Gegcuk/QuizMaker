package uk.gegc.quizmaker.features.live.application.impl;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class LiveTeamAllocationTest {
    @Test
    void assignsShuffledMembersRatherThanAlternatingTheInputOrder() {
        UUID first = new UUID(0, 1);
        UUID second = new UUID(0, 2);
        UUID third = new UUID(0, 3);
        UUID fourth = new UUID(0, 4);
        UUID fifth = new UUID(0, 5);
        Random selectFirstOnEverySwap = new Random(0) {
            @Override public int nextInt(int bound) { return 0; }
        };

        var allocation = LiveTeamServiceImpl.allocate(List.of(first, second, third, fourth, fifth), 2, selectFirstOnEverySwap);

        assertThat(allocation).containsExactlyInAnyOrderEntriesOf(Map.of(second, 1, third, 2, fourth, 1, fifth, 2, first, 1));
    }
}
