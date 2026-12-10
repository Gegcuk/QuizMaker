package uk.gegc.quizmaker.features.live.infra.scheduling;

import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import uk.gegc.quizmaker.features.live.application.LiveScoringWork;
import uk.gegc.quizmaker.features.live.domain.model.LiveRoundScoringException;

@Component
@ConditionalOnProperty(name = "quizmaker.live.scoring.enabled", havingValue = "true")
public class LiveScoringScheduler {
    private static final Logger log = LoggerFactory.getLogger(LiveScoringScheduler.class);

    private final LiveScoringWork work;

    public LiveScoringScheduler(LiveScoringWork work) {
        this.work = work;
    }

    @Scheduled(fixedDelay = 1, timeUnit = TimeUnit.SECONDS, scheduler = "liveScoringSchedulerExecutor")
    public void poll() {
        try {
            work.poll();
        } catch (LiveRoundScoringException failure) {
            log.warn("Live scoring poll did not complete: reason={}", failure.reason());
        }
    }
}
