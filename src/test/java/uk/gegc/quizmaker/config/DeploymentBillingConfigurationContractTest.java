package uk.gegc.quizmaker.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("Deployment billing configuration contract")
class DeploymentBillingConfigurationContractTest {

    private static final Path DEPLOYMENT_WORKFLOW = Path.of(".github/workflows/deploy-backend.yml");
    private static final Path DEPLOYMENT_COMPOSE_FILE = Path.of("server/backend/docker-compose.yml");
    private static final Path PRODUCTION_ENVIRONMENT_EXAMPLE = Path.of("server/backend/env.production.example");

    @Test
    @DisplayName("does not advertise or forward unsupported production billing overrides")
    void deploymentConfiguration_keepsUnsupportedBillingOverridesAbsent() throws IOException {
        for (Path configuration : new Path[]{
                DEPLOYMENT_WORKFLOW, DEPLOYMENT_COMPOSE_FILE, PRODUCTION_ENVIRONMENT_EXAMPLE
        }) {
            assertThat(Files.readString(configuration))
                    .as("unsupported billing overrides in %s", configuration)
                    .doesNotContain(
                            "BILLING_RESERVATION_TTL_MINUTES",
                            "BILLING_SAFETY_FACTOR",
                            "BILLING_CURRENCY"
                    );
        }
    }

    @Test
    @DisplayName("preflights the candidate with the same Compose settings used to start it")
    void deploymentWorkflow_usesTypedBillingPreflightBeforeCandidateStartup() throws IOException {
        String workflow = Files.readString(DEPLOYMENT_WORKFLOW);
        String compose = Files.readString(DEPLOYMENT_COMPOSE_FILE);
        String rollout = Files.readString(Path.of("server/backend/rollout_backend.py"));

        String canonicalFallback = "QM_DEPLOY_BILLING_TOKEN_TO_LLM_RATIO: ${{ secrets.BILLING_TOKEN_TO_LLM_RATIO || '1000' }}";
        String preflight = "run([*compose, \"run\", \"--rm\", \"--no-deps\", \"quizmaker-backend\", \"--config-preflight\"]";
        String startup = "candidate = run([*compose, \"run\", \"-d\", \"--no-deps\"";

        assertThat(workflow).contains(canonicalFallback, "rollout_backend.py\" \"$candidate_env\" \"$mysql_container\"");
        assertThat(workflow).doesNotContain("docker run --rm --env-file .env", "docker start \"$mysql_container\"");
        assertThat(compose).contains("- BILLING_TOKEN_TO_LLM_RATIO=${BILLING_TOKEN_TO_LLM_RATIO}");
        assertThat(rollout.indexOf(preflight)).isNotNegative().isLessThan(rollout.indexOf(startup));
    }
}
