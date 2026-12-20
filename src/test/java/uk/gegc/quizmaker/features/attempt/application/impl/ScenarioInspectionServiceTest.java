package uk.gegc.quizmaker.features.attempt.application.impl;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import uk.gegc.quizmaker.features.attempt.application.ScenarioInspectionAuthority;
import uk.gegc.quizmaker.features.attempt.application.ScenarioInspectionService.InspectionException;
import uk.gegc.quizmaker.features.attempt.audit.application.ExecutionAuditService;
import uk.gegc.quizmaker.features.attempt.audit.application.ExecutionAuditService.AuditedRead;
import uk.gegc.quizmaker.features.attempt.audit.domain.ExecutionAudit.Operation;
import uk.gegc.quizmaker.features.attempt.domain.repository.AttemptAccessRepository;
import uk.gegc.quizmaker.features.attempt.domain.repository.AttemptExpiryRepository;
import uk.gegc.quizmaker.features.attempt.domain.repository.BranchingRepository;
import uk.gegc.quizmaker.features.attempt.domain.repository.ScenarioInspectionRepository;
import uk.gegc.quizmaker.features.quiz.application.ScenarioAuthorInspection;
import uk.gegc.quizmaker.features.quiz.domain.repository.ScenarioExecutionSource;
import uk.gegc.quizmaker.features.user.application.AuthenticatedUserLookup;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static uk.gegc.quizmaker.features.attempt.application.ScenarioInspectionService.Failure.NOT_FOUND;

class ScenarioInspectionServiceTest {
    @Test void deniesBothPagesWhenAuthorityIsMissingOrAmbiguous() {
        var first = mock(ScenarioInspectionAuthority.class);
        var second = mock(ScenarioInspectionAuthority.class);
        var store = mock(ScenarioInspectionRepository.class);
        var author = mock(ScenarioAuthorInspection.class);
        var users = mock(AuthenticatedUserLookup.class);
        var audit = mock(ExecutionAuditService.class);
        when(audit.read(eq(Operation.PROTECTED_INVESTIGATION), any())).thenAnswer(call -> {
            Supplier<AuditedRead<Object>> read = call.getArgument(1);
            return read.get().projection();
        });

        for (var authorities : List.of(List.<ScenarioInspectionAuthority>of(), List.of(first, second))) {
            var inspection = new ScenarioInspectionServiceImpl(store, mock(AttemptAccessRepository.class),
                    mock(BranchingRepository.class), mock(AttemptExpiryRepository.class),
                    mock(ScenarioExecutionSource.class), author, authorities, audit, users, Clock.systemUTC(),
                    new SimpleMeterRegistry());
            assertThatThrownBy(() -> inspection.graph(UUID.randomUUID(), UUID.randomUUID(), 0, 1))
                    .isInstanceOfSatisfying(InspectionException.class, failure ->
                            assertThat(failure.failure()).isEqualTo(NOT_FOUND));
            assertThatThrownBy(() -> inspection.history(UUID.randomUUID(), 0, null, 1))
                    .isInstanceOfSatisfying(InspectionException.class, failure ->
                            assertThat(failure.failure()).isEqualTo(NOT_FOUND));
        }
        verifyNoInteractions(first, second, store, author, users);
    }
}
