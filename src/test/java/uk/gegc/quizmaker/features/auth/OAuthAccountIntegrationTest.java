package uk.gegc.quizmaker.features.auth;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.test.context.NestedTestConfiguration;
import uk.gegc.quizmaker.BaseIntegrationTest;
import uk.gegc.quizmaker.shared.testing.SharedRollbackContext;

import static org.springframework.test.context.NestedTestConfiguration.EnclosingConfiguration.OVERRIDE;

/** Only the outer suite closes the context. Each case still gets its own test transaction. */
@ExtendWith(SharedRollbackContext.class)
class OAuthAccountIntegrationTest extends BaseIntegrationTest {
    @Nested
    @NestedTestConfiguration(OVERRIDE)
    class Controller extends OAuthAccountControllerIntegrationTest {}

    @Nested
    @NestedTestConfiguration(OVERRIDE)
    class Service extends OAuthAccountServiceIntegrationTest {}
}
