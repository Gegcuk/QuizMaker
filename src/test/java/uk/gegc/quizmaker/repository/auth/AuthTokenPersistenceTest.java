package uk.gegc.quizmaker.repository.auth;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.Tag;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import uk.gegc.quizmaker.shared.testing.SharedRollbackContext;

@Tag("db-serial")
@DataJpaTest
@ActiveProfiles("test-mysql")
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties = {"spring.flyway.enabled=false", "spring.jpa.hibernate.ddl-auto=update"})
@ExtendWith(SharedRollbackContext.class)
class AuthTokenPersistenceTest {
    @Nested
    class PasswordReset extends PasswordResetTokenRepositoryTest {}

    @Nested
    class EmailVerification extends EmailVerificationTokenRepositoryTest {}
}
