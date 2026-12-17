package uk.gegc.quizmaker.features.quiz.api;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.ThrowableProxyUtil;
import ch.qos.logback.core.read.ListAppender;
import org.slf4j.LoggerFactory;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** Capture the real appenders' input, including nested failures, and restore each logger afterwards. */
public final class GenerationLogCapture implements AutoCloseable {
    private final Map<Logger, Level> levels = new LinkedHashMap<>();
    private final ListAppender<ILoggingEvent> events = new ListAppender<>();

    public GenerationLogCapture(String... names) {
        events.start();
        for (String name : names) {
            var logger = (Logger) LoggerFactory.getLogger(name);
            levels.put(logger, logger.getLevel());
            logger.setLevel(Level.TRACE);
            logger.addAppender(events);
            logger.debug("Generation logging control");
        }
    }

    public void assertNoPrivateData() {
        for (Logger logger : levels.keySet()) {
            logger.debug("Generation logging restored");
            assertThat(events.list).filteredOn(e -> e.getLoggerName().equals(logger.getName()))
                    .extracting(ILoggingEvent::getFormattedMessage)
                    .contains("Generation logging control", "Generation logging restored");
        }
        assertThat(events.list).allSatisfy(event -> {
            assertThat(event.getFormattedMessage()).doesNotContain("PRIVATE_", "UNTRUSTED DOCUMENT SOURCE");
            if (event.getThrowableProxy() != null) {
                assertThat(ThrowableProxyUtil.asString(event.getThrowableProxy())).doesNotContain("PRIVATE_");
            }
        });
    }

    public void assertMessage(String fragment) {
        assertThat(events.list).anySatisfy(event -> assertThat(event.getFormattedMessage()).contains(fragment));
    }

    @Override
    public void close() {
        levels.forEach((logger, level) -> {
            logger.detachAppender(events);
            logger.setLevel(level);
        });
        events.stop();
    }
}
