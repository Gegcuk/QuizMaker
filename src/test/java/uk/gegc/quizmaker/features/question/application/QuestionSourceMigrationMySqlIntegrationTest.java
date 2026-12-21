package uk.gegc.quizmaker.features.question.application;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import uk.gegc.quizmaker.features.question.api.dto.DifficultyLevelView;
import uk.gegc.quizmaker.features.quiz.infra.repository.JdbcQuizRevisionRepository;

import java.util.UUID;

import static org.assertj.core.api.Assertions.*;

@Tag("db-serial")
class QuestionSourceMigrationMySqlIntegrationTest {
    @Test void difficultyMigrationKeepsLegacyProvenanceAndChecksNativeStorage() {
        String port = System.getenv().getOrDefault("TEST_MYSQL_PORT", "3306");
        if (!port.matches("[0-9]{1,5}")) throw new IllegalArgumentException("Invalid test MySQL port");
        String name = "difficulty_migration_" + UUID.randomUUID().toString().replace("-", "");
        String base = "jdbc:mysql://127.0.0.1:" + port + "/";
        String options = "?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC";
        String user = System.getenv().getOrDefault("TEST_MYSQL_ADMIN_USERNAME", "root");
        String password = System.getenv().getOrDefault("TEST_MYSQL_ADMIN_PASSWORD", "root");
        var admin = new JdbcTemplate(new DriverManagerDataSource(base + options, user, password));
        String migrator = "difficulty_" + name.substring(name.length() - 14);
        admin.execute("CREATE DATABASE " + name + " CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci");
        try {
            admin.execute("CREATE USER '" + migrator + "'@'%' IDENTIFIED BY 'difficulty-migration-test-only'");
            admin.execute("GRANT ALL PRIVILEGES ON " + name + ".* TO '" + migrator + "'@'%'");
            var source = new DriverManagerDataSource(base + name + options, migrator, "difficulty-migration-test-only");
            var sql = new JdbcTemplate(source);
            // Earlier migrations include global MySQL setup. Exercise V205 separately as the schema migrator.
            Flyway.configure().dataSource(new DriverManagerDataSource(base + name + options, user, password))
                    .target("204").load().migrate();
            var question = UUID.randomUUID();
            var revision = UUID.randomUUID();
            var quizRevision = UUID.randomUUID();
            var owner = UUID.randomUUID();
            sql.update("""
                    INSERT INTO questions(id,type,difficulty,question,content)
                    VALUES (UUID_TO_BIN(?),'TRUE_FALSE','HARD','Legacy prompt','{"answer":true}')
                    """, question.toString());
            sql.update("""
                    INSERT INTO question_revisions(id,question_id,schema_version,question_type,difficulty,question_text,content,created_at)
                    VALUES (UUID_TO_BIN(?),UUID_TO_BIN(?),1,'TRUE_FALSE','HARD','Legacy prompt','{"answer":true}',CURRENT_TIMESTAMP(6))
                    """, revision.toString(), question.toString());
            sql.update("""
                    INSERT INTO quiz_revisions(id,quiz_id,owner_id,schema_version,title,created_at)
                    VALUES (UUID_TO_BIN(?),UUID_TO_BIN(?),UUID_TO_BIN(?),1,'Old quiz',CURRENT_TIMESTAMP(6))
                    """, quizRevision.toString(), UUID.randomUUID().toString(), owner.toString());
            sql.update("""
                    INSERT INTO quiz_revision_items(id,quiz_revision_id,question_revision_id,authored_position)
                    VALUES (UUID_TO_BIN(?),UUID_TO_BIN(?),UUID_TO_BIN(?),0)
                    """, UUID.randomUUID().toString(), quizRevision.toString(), revision.toString());

            var migration = Flyway.configure().dataSource(source).target("205").load();
            assertThat(migration.migrate().migrationsExecuted).isOne();
            assertThat(migration.migrate().migrationsExecuted).isZero();
            var reader = new JdbcQuizRevisionRepository(new NamedParameterJdbcTemplate(source));
            var snapshot = reader.findById(owner, quizRevision).orElseThrow().items().get(0).question();
            assertThat(DifficultyLevelView.from(snapshot.difficulty(), snapshot.difficultyLevel()))
                    .isEqualTo(new DifficultyLevelView("difficulty-scale/v1", 4, "Hard", DifficultyLevelView.Provenance.LEGACY_ENUM));
            assertThat(sql.update("UPDATE questions SET difficulty='EASY' WHERE id=UUID_TO_BIN(?)",
                    question.toString())).isOne();
            assertThatThrownBy(() -> sql.update("UPDATE questions SET difficulty_grade=2 WHERE id=UUID_TO_BIN(?)",
                    question.toString())).isInstanceOf(DataAccessException.class);

            var nativeRevision = UUID.randomUUID();
            sql.update("""
                    INSERT INTO question_revisions(id,question_id,schema_version,question_type,difficulty,question_text,content,
                        created_at,difficulty_scale_version,difficulty_grade)
                    VALUES (UUID_TO_BIN(?),UUID_TO_BIN(?),1,'TRUE_FALSE','HARD','New prompt','{"answer":true}',
                        CURRENT_TIMESTAMP(6),'difficulty-scale/v1',5)
                    """, nativeRevision.toString(), question.toString());
            assertThatThrownBy(() -> sql.update("UPDATE question_revisions SET difficulty_grade=6 WHERE id=UUID_TO_BIN(?)",
                    nativeRevision.toString())).isInstanceOf(DataAccessException.class);
            assertThatThrownBy(() -> sql.update("""
                    UPDATE question_revisions SET difficulty='EASY' WHERE id=UUID_TO_BIN(?)
                    """, nativeRevision.toString())).isInstanceOf(DataAccessException.class);
            assertThat(sql.queryForObject("SELECT difficulty_grade FROM question_revisions WHERE id=UUID_TO_BIN(?)",
                    Integer.class, nativeRevision.toString())).isEqualTo(5);
            assertThat(reader.findById(owner, quizRevision).orElseThrow().items().get(0).question()).isEqualTo(snapshot);
        } finally {
            admin.execute("DROP DATABASE " + name);
            admin.execute("DROP USER IF EXISTS '" + migrator + "'@'%'");
        }
    }

    @Test void legacyRowsRemainUnknownAndRecordedAuthorityCannotBeErasedOrTransferred() {
        String port = System.getenv().getOrDefault("TEST_MYSQL_PORT", "3306");
        if (!port.matches("[0-9]{1,5}")) throw new IllegalArgumentException("Invalid test MySQL port");
        String name = "source_migration_" + UUID.randomUUID().toString().replace("-", "");
        String base = "jdbc:mysql://127.0.0.1:" + port + "/";
        String options = "?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC";
        String user = System.getenv().getOrDefault("TEST_MYSQL_ADMIN_USERNAME", "root");
        String password = System.getenv().getOrDefault("TEST_MYSQL_ADMIN_PASSWORD", "root");
        var admin = new JdbcTemplate(new DriverManagerDataSource(base + options, user, password));
        String migrationUser = "source_" + UUID.randomUUID().toString().replace("-", "").substring(0, 20);
        admin.execute("CREATE DATABASE " + name + " CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci");
        try {
            admin.execute("CREATE USER '" + migrationUser + "'@'%' IDENTIFIED BY 'source-migration-test-only'");
            admin.execute("GRANT ALL PRIVILEGES ON " + name + ".* TO '" + migrationUser + "'@'%'");
            // Match CI's schema-scoped migrator rather than accidentally relying on root/SUPER.
            var source = new DriverManagerDataSource(base + name + options, migrationUser, "source-migration-test-only");
            var sql = new JdbcTemplate(source);
            assertThat(sql.queryForList("SHOW GRANTS", String.class))
                    .noneMatch(grant -> grant.contains("SUPER") || grant.startsWith("GRANT ALL PRIVILEGES ON *.*"));
            Flyway.configure().dataSource(source).locations("classpath:db/migration").target("93").load().migrate();
            sql.update("""
                    INSERT INTO questions(id,type,difficulty,question,content)
                    VALUES(UNHEX(LPAD('1',32,'0')),'TRUE_FALSE','EASY','Existing author content','{"answer":true}')
                    """);
            var migration = Flyway.configure().dataSource(source).locations("classpath:db/migration").target("94").load();
            assertThat(migration.migrate().migrationsExecuted).isEqualTo(1);
            assertThat(migration.migrate().migrationsExecuted).isZero();
            assertThat(sql.queryForObject("SELECT source_owner_id FROM questions", byte[].class)).isNull();
            assertThat(sql.queryForObject("SELECT COUNT(*) FROM question_source_confirmations", Integer.class)).isZero();
            assertThat(sql.queryForObject("SELECT COUNT(*) FROM question_source_authorities", Integer.class)).isZero();
            assertThat(sql.queryForObject("SELECT question FROM questions", String.class)).isEqualTo("Existing author content");
            sql.update("UPDATE questions SET source_owner_id=UNHEX(LPAD('2',32,'0'))");
            assertThatThrownBy(() -> sql.update("""
                    INSERT INTO question_source_authorities VALUES(UNHEX(LPAD('1',32,'0')),UNHEX(LPAD('3',32,'0')))
                    """)).isInstanceOf(DataAccessException.class);
            sql.update("INSERT INTO question_source_authorities VALUES(UNHEX(LPAD('1',32,'0')),UNHEX(LPAD('2',32,'0')))");
            assertThatThrownBy(() -> sql.update("UPDATE questions SET source_owner_id=NULL")).isInstanceOf(DataAccessException.class);
            assertThatThrownBy(() -> sql.update("UPDATE questions SET source_owner_id=UNHEX(LPAD('3',32,'0'))"))
                    .isInstanceOf(DataAccessException.class);
            sql.update("UPDATE questions SET question='Ordinary edits still work', is_deleted=TRUE");
            assertThat(sql.queryForObject("SELECT HEX(source_owner_id) FROM questions", String.class)).isEqualTo("0".repeat(31) + "2");
        } finally {
            admin.execute("DROP DATABASE " + name);
            admin.execute("DROP USER IF EXISTS '" + migrationUser + "'@'%'");
        }
    }
}
