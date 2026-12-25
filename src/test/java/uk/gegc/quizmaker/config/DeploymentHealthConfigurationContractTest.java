package uk.gegc.quizmaker.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("Deployment health configuration contract")
class DeploymentHealthConfigurationContractTest {

    private static final String PRIVATE_READINESS = "http://127.0.0.1:8081/actuator/health/readiness";
    private static final String LOCAL_LIVENESS = "http://localhost:8080/actuator/health/liveness";

    @Test
    @DisplayName("Docker image and Compose use readiness for ongoing container health")
    void containerHealthChecks_useReadiness() throws IOException {
        String dockerfile = Files.readString(Path.of("server/backend/Dockerfile"));
        String compose = Files.readString(Path.of("server/backend/docker-compose.yml"));

        assertThat(dockerfile).contains("CMD curl -f " + PRIVATE_READINESS + " || exit 1");
        assertThat(compose).contains("[\"CMD\", \"curl\", \"-f\", \"" + PRIVATE_READINESS + "\"]");
        assertThat(compose).doesNotContain("127.0.0.1:8081:8081");
        assertThat(dockerfile).doesNotContain("/actuator/health/startup");
        assertThat(compose).doesNotContain("/actuator/health/startup");
    }

    @Test
    @DisplayName("Local deployment smoke check uses public liveness after Docker verifies readiness")
    void localDeploymentSmokeCheck_usesPublicLiveness() throws IOException {
        String deployScript = Files.readString(Path.of("server/backend/deploy.sh"));

        assertThat(deployScript).contains("curl -f " + LOCAL_LIVENESS);
        assertThat(deployScript).doesNotContain("localhost:8080/actuator/health/readiness");
    }

    @Test
    @DisplayName("CD verifies canonical public liveness without exposing readiness")
    void productionDeploymentSmokeCheck_usesCanonicalLivenessUrl() throws IOException {
        String workflow = Files.readString(Path.of(".github/workflows/deploy-backend.yml"));
        String rollout = Files.readString(Path.of("server/backend/rollout_backend.py"));

        assertThat(workflow).contains("python3 -B \"$deployment_bundle/rollout_backend.py\" \"$candidate_env\" \"$mysql_container\"");
        assertThat(rollout).contains("PUBLIC_HOST = \"www.quizzence.com\"",
                "PUBLIC_URL = f\"https://{PUBLIC_HOST}/actuator/health/liveness\"",
                "probe(next_port, private=True)", "verify_route(next_port, candidate)",
                "READINESS_URL = \"" + PRIVATE_READINESS + "\"",
                "[\"docker\", \"exec\", container, \"curl\"", "READINESS_URL], failure");
        assertThat(rollout).doesNotContain("https://{PUBLIC_HOST}/actuator/health/readiness", "--insecure");
    }

    @Test
    @DisplayName("Server setup proxies only public liveness and rejects other Actuator paths")
    void nginxTemplate_exposesOnlyLiveness() throws IOException {
        String setupScript = Files.readString(Path.of("server/backend/server-setup.sh"));

        assertThat(setupScript).contains("location = /actuator/health/liveness {");
        assertThat(setupScript).contains("proxy_pass http://localhost:8080;");
        assertThat(setupScript).contains("location /actuator/ {", "return 404;");
        assertThat(setupScript).doesNotContain("location /actuator/ {\n        proxy_pass");
    }
}
