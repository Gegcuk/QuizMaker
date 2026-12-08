package uk.gegc.quizmaker.features.live.domain.model;

import java.util.Collection;
import java.util.HashSet;
import java.util.Map;
import java.util.UUID;

public record LiveTeamRoster(long version, boolean locked, Map<UUID, Integer> assignments) {
    public static final LiveTeamRoster EMPTY = new LiveTeamRoster(0, false, Map.of());

    public LiveTeamRoster {
        assignments = Map.copyOf(assignments);
    }

    public boolean covers(Collection<UUID> activeMembers, int teamCount) {
        var teams = new HashSet<Integer>();
        for (UUID member : activeMembers) {
            Integer team = assignments.get(member);
            if (team == null || team < 1 || team > teamCount) return false;
            teams.add(team);
        }
        return teams.size() == teamCount;
    }
}
