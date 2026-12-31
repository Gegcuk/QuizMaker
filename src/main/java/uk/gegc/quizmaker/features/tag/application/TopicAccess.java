package uk.gegc.quizmaker.features.tag.application;

import uk.gegc.quizmaker.features.quiz.domain.model.revision.QuizPublication.Actor;
import uk.gegc.quizmaker.features.tag.domain.model.TopicTag.*;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

public final class TopicAccess {
    private TopicAccess() { }

    public static boolean allowed(Actor actor, Set<Scope> scopes, Action action, List<TopicScopeAuthority> providers) {
        if (scopes.isEmpty()) return true;
        String permission = switch (action) {
            case USE -> "TAG_READ";
            case CREATE -> "TAG_CREATE";
            case RENAME -> "TAG_UPDATE";
            case RETIRE -> "TAG_DELETE";
        };
        if (!actor.permissions().contains(permission) && !actor.permissions().contains("TAG_ADMIN")) return false;
        var shared = new HashSet<Scope>();
        for (var scope : scopes) {
            if (scope.kind() == Kind.PERSONAL_AUTHOR) {
                if (!scope.id().equals(actor.id())) return false;
            } else shared.add(scope);
        }
        return shared.isEmpty() || providers.size() == 1 && providers.get(0).allows(actor.id(), Set.copyOf(shared), action);
    }
}
