package uk.gegc.quizmaker.features.live.infra.scheduling;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import uk.gegc.quizmaker.features.live.application.LiveRoundRecovery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class LiveRoundRecoverySchedulerTest {
    private final LiveRoundRecovery recovery = mock(LiveRoundRecovery.class);
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withBean(LiveRoundRecovery.class, () -> recovery)
            .withUserConfiguration(LiveRoundRecoveryScheduler.class);

    @Test
    void schedulerIsOffByDefault() {
        runner.run(context -> assertThat(context).doesNotHaveBean(LiveRoundRecoveryScheduler.class));
    }

    @Test
    void enabledSchedulerNeedsExplicitSettingsAndAdvancesScanPosition() {
        runner.withPropertyValues("quizmaker.live.recovery.enabled=true")
                .run(context -> assertThat(context).hasFailed());

        var next = new LiveRoundRecovery.Cursor(null, null);
        var batch = new LiveRoundRecovery.Batch(next, 0, 0, 0, 0);
        when(recovery.runBatch(2, null)).thenReturn(batch);
        when(recovery.runBatch(2, next)).thenReturn(batch);
        runner.withPropertyValues("quizmaker.live.recovery.enabled=true", "quizmaker.live.recovery.batch-size=2",
                "quizmaker.live.recovery.poll-delay=PT1S").run(context -> {
            var scheduler = context.getBean(LiveRoundRecoveryScheduler.class);
            scheduler.poll();
            scheduler.poll();
            verify(recovery).runBatch(2, null);
            verify(recovery).runBatch(2, next);
        });
    }

    @Test
    void invalidBatchBoundOrDelayFailsStartup() {
        runner.withPropertyValues("quizmaker.live.recovery.enabled=true", "quizmaker.live.recovery.batch-size=101",
                "quizmaker.live.recovery.poll-delay=PT1S").run(context -> assertThat(context).hasFailed());
        runner.withPropertyValues("quizmaker.live.recovery.enabled=true", "quizmaker.live.recovery.batch-size=2",
                "quizmaker.live.recovery.poll-delay=PT0S").run(context -> assertThat(context).hasFailed());
    }
}
