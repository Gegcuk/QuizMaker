package uk.gegc.quizmaker.features.attempt.support;

import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Import;
import uk.gegc.quizmaker.features.attempt.application.impl.PracticeLanguageCapture;
import uk.gegc.quizmaker.features.attempt.application.impl.PracticeLanguageProjection;
import uk.gegc.quizmaker.features.attempt.infra.repository.JdbcPracticeLanguageRepository;
import uk.gegc.quizmaker.features.question.infra.translation.JdbcQuestionTranslationRepository;

@TestConfiguration(proxyBeanMethods = false)
@Import({JacksonAutoConfiguration.class, PracticeLanguageCapture.class, PracticeLanguageProjection.class,
        JdbcPracticeLanguageRepository.class, JdbcQuestionTranslationRepository.class})
public class PracticeLanguageTestConfig { }
