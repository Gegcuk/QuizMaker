package uk.gegc.quizmaker;

import org.junit.jupiter.api.Tag;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import jakarta.persistence.EntityManager;
import org.springframework.context.annotation.Import;
import uk.gegc.quizmaker.config.LegacyAnswerMembershipTestConfig;

/** Shared wiring for rollback-only cases. The enclosing suite owns context shutdown. */
@Tag("db-serial")
@SpringBootTest
@AutoConfigureMockMvc
@Import(LegacyAnswerMembershipTestConfig.class)
@ActiveProfiles("test")
@Transactional
@TestPropertySource(properties = {
    "spring.jpa.hibernate.ddl-auto=create-drop",
    "spring.flyway.enabled=false",
    "quizmaker.features.billing=true"
})
public abstract class TransactionalIntegrationFixture {
    @org.springframework.test.context.bean.override.mockito.MockitoBean
    protected uk.gegc.quizmaker.features.auth.application.AuthThrottleService authThrottleService;

    @Autowired
    protected MockMvc mockMvc;
    @Autowired
    protected EntityManager entityManager;
    @Autowired
    protected JdbcTemplate jdbcTemplate;
}
