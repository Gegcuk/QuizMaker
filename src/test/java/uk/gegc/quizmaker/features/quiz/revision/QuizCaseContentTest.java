package uk.gegc.quizmaker.features.quiz.revision;

import org.junit.jupiter.api.Test;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.CaseContent.*;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.CaseContentException;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static uk.gegc.quizmaker.features.quiz.domain.model.revision.CaseContentException.Reason.*;
import static uk.gegc.quizmaker.features.quiz.revision.QuizRevisionCasesTest.cased;

class QuizCaseContentTest {
    @Test
    void preservesOrderAndRequiresDisjointNonemptyRanges() {
        var id = UUID.randomUUID();
        var ordered = List.of(new Range(7, 12), new Range(0, 3), new Range(3, 5));
        assertThat(new Document(id, 0, ordered).ranges()).containsExactlyElementsOf(ordered);
        for (var ranges : List.of(List.of(new Range(0, 0)), List.of(new Range(-1, 0)),
                List.of(new Range(5, 9), new Range(4, 6)), List.of(new Range(3, 8), new Range(3, 8)))) {
            error(INVALID_SELECTION, () -> new Document(id, 0, ranges));
        }
        var sixteen = IntStream.range(0, 16).mapToObj(i -> new Range(i, i + 1)).toList();
        var seventeen = IntStream.range(0, 17).mapToObj(i -> new Range(i, i + 1)).toList();
        assertThat(new Document(id, 0, sixteen).ranges()).hasSize(16);
        error(LIMIT_EXCEEDED, () -> new Document(id, 0, seventeen));
        error(LIMIT_EXCEEDED, () -> new Document(id, 0, List.of(new Range(0, 32767), new Range(32767, 32768))));
    }

    @Test
    void usesUtf8LimitsAndRedactsPrivateValues() {
        var maximum = "😀".repeat(8192);
        assertThat(new Direct(maximum).text()).isEqualTo(maximum);
        error(LIMIT_EXCEEDED, () -> new Direct(maximum + "a"));
        error(INVALID_SELECTION, () -> new Direct(" \n"));
        error(INVALID_SELECTION, () -> new Direct(String.valueOf(Character.MIN_HIGH_SURROGATE)));
        var revision = cased("unit-case-content", 4);
        var source = new Direct(maximum);
        Map<UUID, Source> sources = revision.caseBlocks().stream()
                .collect(Collectors.toMap(block -> block.id(), block -> source));
        assertThat(new Command(revision, sources).toString()).doesNotContain(maximum, revision.title());
        assertThat(source.toString()).doesNotContain(maximum);
        assertThat(new Snapshot(1, maximum).toString()).doesNotContain(maximum);

        var oversized = cased("unit-case-content-oversized", 5);
        Map<UUID, Source> tooBig = oversized.caseBlocks().stream()
                .collect(Collectors.toMap(block -> block.id(), block -> source));
        error(LIMIT_EXCEEDED, () -> new Command(oversized, tooBig));
        error(INVALID_INPUT, () -> new Command(revision, Map.of()));
    }

    static void error(CaseContentException.Reason reason, Runnable work) {
        assertThatThrownBy(work::run).isInstanceOfSatisfying(CaseContentException.class, failure -> {
            assertThat(failure.reason()).isEqualTo(reason);
            assertThat(failure).hasMessage(reason.name()).hasNoCause();
        });
    }
}
