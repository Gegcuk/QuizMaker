package uk.gegc.quizmaker.shared.testing;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.context.config.ConfigDataEnvironmentPostProcessor;
import org.springframework.core.env.StandardEnvironment;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

class LocalVerificationSpringConfigTest {

    @TempDir
    Path fixture;

    @Test
    void classpathLocationsExcludeWorkingDirectoryOverrides() throws Exception {
        Path classpath = fixture.resolve("classpath");
        Path checkout = fixture.resolve("checkout");
        config(classpath, "verification.classpath-root=loaded\nverification.priority=root-profile\n");
        config(classpath.resolve("config"), "spring.datasource.url=jdbc:fixture:classpath\n");
        Files.writeString(classpath.resolve("config/application.properties"), "verification.priority=config-default\n");
        config(checkout, "verification.project-root=loaded\n");
        config(checkout.resolve("config"), "spring.datasource.url=jdbc:fixture:external\n");
        config(checkout.resolve("config/team"), "verification.project-config-child=loaded\n");

        assertThat(load(checkout, classpath, false))
                .contains("datasource=external", "project-root=loaded", "project-config-child=loaded");
        assertThat(load(checkout, classpath, true))
                .contains("datasource=classpath", "classpath-root=loaded", "priority=root-profile",
                        "project-root=null", "project-config-child=null");
    }

    private static void config(Path directory, String content) throws Exception {
        Files.createDirectories(directory);
        Files.writeString(directory.resolve("application-test.properties"), content);
    }

    private String load(Path checkout, Path classpath, boolean classpathOnly) throws Exception {
        // Use a fresh working directory to exercise Boot's default file locations and wildcard search.
        String testClasspath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        String absoluteClasspath = Arrays.stream(testClasspath.split(Pattern.quote(File.pathSeparator)))
                .map(entry -> Path.of(entry).toAbsolutePath().toString())
                .collect(Collectors.joining(File.pathSeparator));
        Path log = fixture.resolve(classpathOnly ? "classpath.log" : "default.log");
        ProcessBuilder builder = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", classpath + File.pathSeparator + absoluteClasspath, ConfigProbe.class.getName())
                .directory(checkout.toFile()).redirectErrorStream(true).redirectOutput(log.toFile());
        var environment = builder.environment();
        environment.clear();
        environment.put("SPRING_PROFILES_ACTIVE", "test");
        environment.put("QUIZMAKER_LOCAL_ENV_FILE", fixture.resolve("absent-dotenv").toString());
        if (classpathOnly) {
            environment.put("SPRING_CONFIG_LOCATION", "optional:classpath:/;optional:classpath:/config/");
        }

        Process process = builder.start();
        try {
            assertThat(process.waitFor(30, TimeUnit.SECONDS)).as("Spring config probe completed").isTrue();
            String output = Files.readString(log);
            assertThat(process.exitValue()).withFailMessage("%s", output).isZero();
            return output;
        } finally {
            if (process.isAlive()) {
                process.destroyForcibly().waitFor(5, TimeUnit.SECONDS);
            }
        }
    }

    public static class ConfigProbe {
        public static void main(String[] args) {
            var environment = new StandardEnvironment();
            ConfigDataEnvironmentPostProcessor.applyTo(environment);
            String source = switch (environment.getProperty("spring.datasource.url", "")) {
                case "jdbc:fixture:classpath" -> "classpath";
                case "jdbc:fixture:external" -> "external";
                default -> "unexpected";
            };
            System.out.println("datasource=" + source);
            System.out.println("classpath-root=" + environment.getProperty("verification.classpath-root"));
            System.out.println("priority=" + environment.getProperty("verification.priority"));
            System.out.println("project-root=" + environment.getProperty("verification.project-root"));
            System.out.println("project-config-child=" + environment.getProperty("verification.project-config-child"));
        }
    }
}
