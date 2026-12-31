package uk.gegc.quizmaker.features.tag.domain.model;

import com.fasterxml.jackson.databind.json.JsonMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import uk.gegc.quizmaker.features.question.infra.mapping.JdbcTopicIds;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.QuizPublication.Actor;
import uk.gegc.quizmaker.features.tag.application.TopicAccess;
import uk.gegc.quizmaker.features.tag.application.TopicScopeAuthority;
import uk.gegc.quizmaker.features.tag.domain.model.TopicTag.*;

import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TopicTagTest {
    @Test void normalizedKeyDoesNotFoldAccentsTranslateOrTreatSeparatorsAsHierarchy() {
        assertThat(TopicTag.displayName("  École / JAVA  ")).isEqualTo("École / JAVA");
        assertThat(TopicTag.key("  École / JAVA  ")).isEqualTo("école / java");
        assertThat(TopicTag.key("École")).isNotEqualTo(TopicTag.key("Ecole"));
        assertThat(TopicTag.key("İ")).isEqualTo("i\u0307");
        assertThat(TopicTag.key("I")).isEqualTo("i");
        assertThat(TopicTag.key("ЯЗЫК")).isEqualTo("язык");
    }

    @ParameterizedTest @ValueSource(strings = {"", "  ", "x\ny", "\uD800", "abcdefghijklmnopqrstuvwxyzabcdefghijklmnopqrstuvwxyz"})
    void invalidNameCannotBecomeAPersistedKey(String value) {
        assertThatThrownBy(() -> TopicTag.key(value)).isInstanceOf(TopicTag.Failure.class);
    }

    @Test void prefixKeysAccountForWordFinalSigmaWithoutChangingIdentityOrExpandingOrdinaryPrefixes() {
        assertThat(TopicTag.key("ΟΣ")).isEqualTo("ος");
        assertThat(TopicTag.key("ΟΣΑ")).isEqualTo("οσα");
        assertThat(TopicTag.prefixKeys(" ΟΣ ")).containsExactly("ος", "οσ");
        assertThat(TopicTag.prefixKeys("ΟΣΑ")).containsExactly("οσα");
        assertThat(TopicTag.prefixKeys("İ")).containsExactly("i\u0307");
        assertThat(TopicTag.prefixKeys("")).isEmpty();
    }

    @Test void sharedScopesRequireExactlyOneAuthoritativeResolverAndTheCorrectOperation() {
        var actor = new Actor(UUID.randomUUID(), Set.of("TAG_ADMIN"));
        var group = new Scope(Kind.GROUP, UUID.randomUUID());
        var org = new Scope(Kind.ORGANIZATION, group.id());
        TopicScopeAuthority grants = (id, scopes, action) ->
                id.equals(actor.id()) && action == Action.USE && scopes.equals(Set.of(group, org));
        var scopes = Set.of(group, org);
        assertThat(TopicAccess.allowed(actor, scopes, Action.USE, List.of())).isFalse();
        assertThat(TopicAccess.allowed(actor, scopes, Action.USE, List.of(grants, grants))).isFalse();
        assertThat(TopicAccess.allowed(actor, scopes, Action.USE, List.of(grants))).isTrue();
        assertThat(TopicAccess.allowed(actor, scopes, Action.RENAME, List.of(grants))).isFalse();
        assertThat(TopicAccess.allowed(actor, Set.of(new Scope(Kind.PERSONAL_AUTHOR, group.id())),
                Action.USE, List.of(grants))).isFalse();
    }

    @Test void publicationEncodingIsCanonicalAndRejectsUnknownOrDuplicateEvidence() throws Exception {
        var first = new UUID(0, 1);
        var last = new UUID(-1, 0);
        var json = new JsonMapper();
        assertThat(JdbcTopicIds.encode(Set.of())).isNull();
        var encoded = JdbcTopicIds.encode(Set.of(last, first));
        assertThat(JdbcTopicIds.decode(json.readTree(encoded))).containsExactlyInAnyOrder(first, last);
        for (var invalid : List.of(List.of(first, first), List.of(last, first), List.of("legacy"), List.of())) {
            assertThatThrownBy(() -> JdbcTopicIds.decode(json.valueToTree(invalid)))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }
}
