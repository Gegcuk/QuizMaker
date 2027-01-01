package uk.gegc.quizmaker.features.quizgroup.domain.repository;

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
@TestPropertySource(properties = {"spring.flyway.enabled=false", "spring.jpa.hibernate.ddl-auto=create"})
@ExtendWith(SharedRollbackContext.class)
class QuizGroupPersistenceTest {
    @Nested
    class Groups extends QuizGroupRepositoryTest {}

    @Nested
    class Memberships extends QuizGroupMembershipRepositoryTest {}
}
