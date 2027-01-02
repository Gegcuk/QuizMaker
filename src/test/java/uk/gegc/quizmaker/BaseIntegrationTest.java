package uk.gegc.quizmaker;

import org.springframework.test.annotation.DirtiesContext;

/** Standalone integration tests and the outer classes of grouped tests close their schema after use. */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
public abstract class BaseIntegrationTest extends TransactionalIntegrationFixture {
}
