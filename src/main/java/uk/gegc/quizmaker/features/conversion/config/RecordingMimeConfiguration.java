package uk.gegc.quizmaker.features.conversion.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(RecordingMimeProperties.class)
class RecordingMimeConfiguration {
}
