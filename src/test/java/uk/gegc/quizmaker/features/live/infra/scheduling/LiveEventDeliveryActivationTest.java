package uk.gegc.quizmaker.features.live.infra.scheduling;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.transaction.PlatformTransactionManager;
import uk.gegc.quizmaker.features.live.application.LiveEventDelivery;
import uk.gegc.quizmaker.features.live.application.LiveEventTransport;
import uk.gegc.quizmaker.features.live.application.impl.LiveEventDeliveryImpl;
import uk.gegc.quizmaker.features.live.config.LiveOutboxSchedulingConfig;
import uk.gegc.quizmaker.features.live.domain.repository.LiveRoundOutboxRepository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class LiveEventDeliveryActivationTest {
    private final ApplicationContextRunner context = new ApplicationContextRunner()
            .withUserConfiguration(LiveEventDeliveryImpl.class, LiveEventDeliveryScheduler.class, LiveOutboxSchedulingConfig.class)
            .withBean(LiveRoundOutboxRepository.class, () -> mock(LiveRoundOutboxRepository.class))
            .withBean(PlatformTransactionManager.class, () -> mock(PlatformTransactionManager.class))
            .withBean(MeterRegistry.class, SimpleMeterRegistry::new);

    @Test void deliveryAndSchedulingAreAbsentByDefault() {
        context.withBean(LiveEventTransport.class, () -> mock(LiveEventTransport.class)).run(application -> {
            assertThat(application).doesNotHaveBean(LiveEventDelivery.class);
            assertThat(application).doesNotHaveBean(LiveEventDeliveryScheduler.class);
            assertThat(application).doesNotHaveBean("liveOutboxScheduler");
        });
    }

    @Test void explicitActivationRequiresARealTransportBean() {
        var enabled = context.withPropertyValues("quizmaker.live.outbox.enabled=true");
        enabled.run(application -> assertThat(application.getStartupFailure())
                .hasStackTraceContaining(LiveEventTransport.class.getName()));
        enabled.withBean(LiveEventTransport.class, () -> (session, event) -> LiveEventTransport.Result.ACCEPTED)
                .run(application -> {
                    assertThat(application).hasSingleBean(LiveEventDelivery.class);
                    assertThat(application).hasSingleBean(LiveEventDeliveryScheduler.class);
                    assertThat(application).hasBean("liveOutboxScheduler");
                });
    }
}
