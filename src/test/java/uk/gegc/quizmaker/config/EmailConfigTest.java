package uk.gegc.quizmaker.config;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.mail.MailSenderAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.ActiveProfiles;
import uk.gegc.quizmaker.shared.config.EmailConfig;

import static org.assertj.core.api.Assertions.assertThat;

@Tag("db-serial")
@SpringBootTest(classes = EmailConfig.class, webEnvironment = SpringBootTest.WebEnvironment.NONE)
@ImportAutoConfiguration(MailSenderAutoConfiguration.class)
@ActiveProfiles("test")
class EmailConfigTest {

    @Autowired
    private JavaMailSender mailSender;

    @Test
    void emailConfiguration_ShouldBeProperlyConfigured() {
        // Verify that the JavaMailSender is properly configured
        assertThat(mailSender).isNotNull();
        
        // The mailSender should be able to create messages
        assertThat(mailSender.createMimeMessage()).isNotNull();
    }
}
