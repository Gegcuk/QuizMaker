package uk.gegc.quizmaker;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.jdbc.JdbcTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import javax.sql.DataSource;

import static org.assertj.core.api.Assertions.assertThat;

@Tag("db-serial")
@JdbcTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@ActiveProfiles("test-mysql")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
public class QuizMakerDataSourceTest {

    @Autowired
    DataSource dataSource;

    @Test
    void canConnectToDatabase() throws Exception {
        try (var conn = dataSource.getConnection()) {
            assertThat(conn.getMetaData().getDatabaseProductName()).isEqualTo("MySQL");
            assertThat(conn.getCatalog()).isIn("quizmaker_test_mysql", "quizmakerdb");
            try (var statement = conn.createStatement();
                 var result = statement.executeQuery("SELECT DATABASE()")) {
                assertThat(result.next()).isTrue();
                assertThat(result.getString(1)).isEqualTo(conn.getCatalog());
            }
        }
    }

}
