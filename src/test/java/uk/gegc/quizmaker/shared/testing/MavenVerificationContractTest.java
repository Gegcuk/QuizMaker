package uk.gegc.quizmaker.shared.testing;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.yaml.snakeyaml.Yaml;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("Maven verification contract")
class MavenVerificationContractTest {

    private static final List<String> LIVE_PROVIDER_TEST_FILES = List.of(
            "RealAiQuizGenerationIntegrationTest.java",
            "ProductionReadinessValidationTest.java",
            "RealStripeApiIntegrationTest.java",
            "RealStripeCliE2ETest.java",
            "StripeCliE2ETest.java",
            "RealAiStripeEndToEndIntegrationTest.java",
            "StripeIntegrationTest.java",
            "RealAwsSesE2ETest.java"
    );

    @Test
    @DisplayName("CI budgets Maven separately from test forks without overriding agents or worker counts")
    void ciJvmBudgets_boundMavenAndEveryTestFork() throws Exception {
        var workflow = (Map<?, ?>) new Yaml().load(
                Files.readString(projectDirectory().resolve(".github/workflows/ci.yml")));
        var build = (Map<?, ?>) ((Map<?, ?>) workflow.get("jobs")).get("build-and-test");
        var environment = (Map<?, ?>) build.get("env");
        assertThat(environment.get("JAVA_TOOL_OPTIONS")).isEqualTo("-Xms256m -Xmx2g");
        assertThat(environment.get("MAVEN_OPTS")).isEqualTo("-Xms128m -Xmx1g -XshowSettings:vm");

        // Surefire command-line flags would take precedence over inherited JAVA_TOOL_OPTIONS.
        NodeList argLines = readPom().getElementsByTagName("argLine");
        for (int index = 0; index < argLines.getLength(); index++) {
            assertThat(argLines.item(index).getTextContent())
                    .doesNotContain("-Xmx", "-XX:MaxHeapSize", "-XX:MaxRAMPercentage");
        }
        // Exercise the effective fork budget in CI/the safe local launcher; ordinary IDE runs
        // may deliberately choose their own JVM options and still validate the workflow above.
        String inheritedOptions = System.getenv("JAVA_TOOL_OPTIONS");
        if (inheritedOptions != null && inheritedOptions.contains("-Xmx2g")) {
            assertThat(Runtime.getRuntime().maxMemory()).isEqualTo(2L * 1024 * 1024 * 1024);
        }
    }

    @Test
    @DisplayName("default verification excludes live providers and bounds parallel workers")
    void defaultVerification_isOfflineAndBounded() throws Exception {
        Document pom = readPom();

        Element enforcer = findPlugin(pom, "maven-enforcer-plugin").orElseThrow();
        assertThat(textOfDescendant(enforcer, "version")).isEqualTo("3.5.0");
        assertThat(textOfDescendant(enforcer, "requireJavaVersion", "version")).isEqualTo("[17,18)");

        Element parallel = findExecution(pom, "tests-parallel").orElseThrow();
        assertThat(textOfDescendant(parallel, "excludedGroups")).isEqualTo("db-serial,real-provider");
        String parallelConfiguration = textOfDescendant(parallel, "configurationParameters");
        assertThat(parallelConfiguration)
                .contains("junit.jupiter.execution.parallel.enabled=true")
                .contains("junit.jupiter.execution.parallel.config.strategy=fixed")
                .contains("junit.jupiter.execution.parallel.config.fixed.parallelism=4")
                .contains("junit.jupiter.execution.parallel.config.fixed.max-pool-size=4");

        Element serial = findExecution(pom, "tests-db-serial").orElseThrow();
        assertThat(textOfDescendant(serial, "groups")).isEqualTo("db-serial");
        assertThat(textOfDescendant(serial, "excludedGroups")).isEqualTo("${real-provider-excluded-groups}");
        assertThat(textOfDescendant(serial, "quizmaker.tests.live-provider"))
                .isEqualTo("${live-provider-tests.enabled}");
        assertThat(projectProperty(pom, "real-provider-excluded-groups")).isEqualTo("real-provider");
        assertThat(projectProperty(pom, "live-provider-tests.enabled")).isEqualTo("false");

        Element surefire = findPlugin(pom, "maven-surefire-plugin").orElseThrow();
        Element junitPlatformProvider = findElementWithDirectChildText(
                surefire,
                "dependency",
                "artifactId",
                "surefire-junit-platform"
        ).orElseThrow();
        assertThat(directChildText(junitPlatformProvider, "groupId"))
                .contains("org.apache.maven.surefire");
        assertThat(directChildText(junitPlatformProvider, "version"))
                .contains("${maven-surefire-plugin.version}");
        assertThat(surefire.getTextContent()).doesNotContain(LIVE_PROVIDER_TEST_FILES.toArray(String[]::new));
    }

    @Test
    @DisplayName("Only the three JaCoCo agents filter classes, never the reports or checks")
    void coverageScope_isLimitedToAgentExecutions() throws Exception {
        Document pom = readPom();
        for (String id : List.of("prepare-agent", "prepare-context-agent", "prepare-exclusive-context-agent")) {
            Element agent = findExecution(pom, id).orElseThrow();
            assertThat(textOfDescendant(agent, "goal")).isEqualTo("prepare-agent");
            assertThat(textOfDescendant(agent, "includes")).isEqualTo("uk.gegc.quizmaker.*");
        }
        NodeList plugins = pom.getElementsByTagName("plugin");
        for (int i = 0; i < plugins.getLength(); i++) {
            Element plugin = (Element) plugins.item(i);
            if (directChildText(plugin, "artifactId").filter("jacoco-maven-plugin"::equals).isEmpty()) continue;
            assertThat(plugin.getElementsByTagName("excludes").getLength()).isZero();
            NodeList includes = plugin.getElementsByTagName("includes");
            for (int j = 0; j < includes.getLength(); j++) {
                Node parent = includes.item(j).getParentNode();
                if ("fileSet".equals(parent.getNodeName())) continue; // Input files for jacoco:merge.
                Element execution = (Element) parent.getParentNode();
                assertThat(execution.getTagName()).isEqualTo("execution");
                assertThat(textOfDescendant(execution, "goal")).isEqualTo("prepare-agent");
            }
        }
    }

    @Test
    @DisplayName("context profile isolates forks and merges coverage before the unchanged check")
    void contextProfile_preservesCompleteVerification() throws Exception {
        Element profile = findElementWithDirectChildText(readPom().getDocumentElement(), "profile", "id", "context-forks").orElseThrow();
        Element contexts = findElementWithDirectChildText(profile, "execution", "id", "tests-context").orElseThrow();
        assertThat(textOfDescendant(contexts, "forkCount")).isEqualTo("${context.workers}");
        assertThat(textOfDescendant(contexts, "reuseForks")).isEqualTo("true");
        assertThat(textOfDescendant(contexts, "excludedGroups")).isEqualTo("real-provider");
        assertThat(textOfDescendant(contexts, "configurationParameters")).contains("junit.jupiter.execution.parallel.enabled=false");
        assertThat(textOfDescendant(contexts, "TEST_MYSQL_PORT")).isEqualTo("${context.worker.port}");
        assertThat(textOfDescendant(contexts, "argLine")).contains("@{contextArgLine}", "-Dquizmaker.tests.context-fork=${context.worker.id}");
        assertThat(textOfDescendant(profile, "context.worker.id")).isEqualTo("${surefire.forkNumber}");
        assertThat(textOfDescendant(profile, "context.worker.port")).isEqualTo("3390${surefire.forkNumber}");
        assertThat(textOfDescendant(contexts, "excludesFile")).endsWith("/tools/testing/context-exclusive-excludes.txt");
        Element exclusive = findElementWithDirectChildText(profile, "execution", "id", "tests-context-exclusive").orElseThrow();
        assertThat(textOfDescendant(exclusive, "phase")).isEqualTo("test");
        assertThat(contexts.compareDocumentPosition(exclusive) & Node.DOCUMENT_POSITION_FOLLOWING).isNotZero();
        assertThat(textOfDescendant(exclusive, "includesFile")).isEqualTo("${context.exclusiveIncludesFile}");
        assertThat(textOfDescendant(profile, "context.exclusiveIncludesFile"))
                .isEqualTo("${project.basedir}/tools/testing/context-exclusive-suites.txt");
        assertThat(textOfDescendant(exclusive, "reportsDirectory")).endsWith("/surefire-reports/context-exclusive");
        assertThat(textOfDescendant(exclusive, "forkCount")).isEqualTo("1");
        assertThat(textOfDescendant(exclusive, "excludedGroups")).isEqualTo("real-provider");
        assertThat(textOfDescendant(exclusive, "configurationParameters")).contains("junit.jupiter.execution.parallel.enabled=false");
        assertThat(textOfDescendant(exclusive, "TEST_MYSQL_PORT")).isEqualTo("${context.exclusive.port}");
        assertThat(textOfDescendant(profile, "context.exclusive.port")).isEqualTo("33901");
        assertThat(textOfDescendant(exclusive, "argLine"))
                .contains("@{contextExclusiveArgLine}", "-Dquizmaker.tests.context-fork=1", "-Dquizmaker.tests.exclusive-context=true");
        Element exclusiveAgent = findElementWithDirectChildText(profile, "execution", "id", "prepare-exclusive-context-agent").orElseThrow();
        assertThat(textOfDescendant(exclusiveAgent, "propertyName")).isEqualTo("contextExclusiveArgLine");
        assertThat(textOfDescendant(exclusiveAgent, "destFile")).endsWith("/jacoco-context/exclusive.exec");
        Element fast = findElementWithDirectChildText(profile, "execution", "id", "tests-parallel").orElseThrow();
        assertThat(textOfDescendant(fast, "excludesFile")).endsWith("/tools/testing/context-excludes.txt");
        Element serial = findElementWithDirectChildText(profile, "execution", "id", "tests-db-serial").orElseThrow();
        assertThat(textOfDescendant(serial, "phase")).isEqualTo("none");
        Element merge = findElementWithDirectChildText(profile, "execution", "id", "merge-context-coverage").orElseThrow();
        Element report = findElementWithDirectChildText(profile, "execution", "id", "report-context-coverage").orElseThrow();
        assertThat(textOfDescendant(merge, "phase")).isEqualTo("prepare-package");
        assertThat(textOfDescendant(report, "phase")).isEqualTo("prepare-package");
        assertThat(merge.getTextContent()).contains("jacoco-context/*.exec");
        Element requiredCoverage = findElementWithDirectChildText(profile, "execution", "id", "require-merged-coverage").orElseThrow();
        assertThat(requiredCoverage.getTextContent()).contains("/jacoco-context/exclusive.exec");
        assertThat(merge.compareDocumentPosition(report) & Node.DOCUMENT_POSITION_FOLLOWING).isNotZero();
        Element check = findElementWithDirectChildText(profile, "execution", "id", "check").orElseThrow();
        assertThat(textOfDescendant(check, "dataFile")).endsWith("/jacoco-merged.exec");
        String workflow = Files.readString(projectDirectory().resolve(".github/workflows/ci.yml"));
        assertThat(workflow).contains("CONTEXT_TEST_WORKERS:", "vars.CONTEXT_TEST_WORKERS || '0'",
                "Validate complete context evidence", "Clean up isolated context databases", "--scope full",
                "target/context-exclusive-worker/**");
        assertThat(workflow.indexOf("Validate complete context evidence"))
                .isLessThan(workflow.indexOf("Upload tested backend artifact"));
    }

    @Test
    @DisplayName("live provider profile explicitly opts into provider calls")
    void liveProviderProfile_enablesOnlyTheDedicatedSerialExecution() throws Exception {
        Document pom = readPom();
        Element profile = findElementWithDirectChildText(pom.getDocumentElement(), "profile", "id", "live-provider-tests")
                .orElseThrow();

        Element properties = (Element) profile.getElementsByTagName("properties").item(0);
        assertThat(directChildText(properties, "real-provider-excluded-groups").orElseThrow()).isEmpty();
        assertThat(directChildText(properties, "live-provider-tests.enabled")).contains("true");
    }

    @Test
    void dependencyPreparationCompilesOnlyThisContractAndCannotPackage() throws Exception {
        Element profile = findElementWithDirectChildText(readPom().getDocumentElement(), "profile", "id", "ci-warmup")
                .orElseThrow();
        Element compiler = findElementWithDirectChildText(profile, "plugin", "artifactId", "maven-compiler-plugin")
                .orElseThrow();
        assertThat(textOfDescendant(profile, "directory")).isEqualTo("${project.basedir}/target/ci-warmup");
        assertThat(textOfDescendant(compiler, "skipMain")).isEqualTo("true");
        assertThat(compiler.getElementsByTagName("testInclude").getLength()).isOne();
        assertThat(textOfDescendant(compiler, "testInclude")).isEqualTo(getClass().getName().replace('.', '/') + ".java");
        assertThat(compiler.getElementsByTagName("annotationProcessorPaths").getLength()).isZero();
        Element guard = findElementWithDirectChildText(profile, "execution", "id", "reject-warmup-package").orElseThrow();
        assertThat(textOfDescendant(guard, "phase")).isEqualTo("prepare-package");
        assertThat(guard.getElementsByTagName("alwaysFail").getLength()).isOne();
    }

    @Test
    @DisplayName("CI runs Maven offline inside a network namespace with only MySQL reachable")
    void ciVerification_deniesExternalNetworkAndUsesFakeProviderCredentials() throws Exception {
        String workflow = Files.readString(projectDirectory().resolve(".github/workflows/ci.yml"));
        String testProperties = Files.readString(projectDirectory().resolve("src/test/resources/application-test.properties"));
        String mysqlTestProperties = Files.readString(
                projectDirectory().resolve("src/test/resources/application-test-mysql.properties")
        );
        String mavenRuntimeWarmup =
                "./mvnw -B -Pci-warmup -DskipTests=false -Dtest=MavenVerificationContractTest clean test";
        String isolatedVerification = "./mvnw -o -B -T 1C -DskipTests=false clean verify";

        assertThat(workflow)
                .contains("OPENAI_API_KEY: 'sk-ci-offline-not-real'")
                .contains("STRIPE_SECRET_KEY: 'sk_test_ci_offline_not_real'")
                .contains("STRIPE_WEBHOOK_SECRET: 'whsec_ci_offline_not_real'")
                .contains("AWS_ACCESS_KEY_ID: 'ci-offline-not-real'")
                .contains("AWS_SECRET_ACCESS_KEY: 'ci-offline-not-real'")
                .contains("RUN_REAL_SES_TESTS: 'true'")
                .contains("TEST_SES_RECIPIENT_EMAIL: 'ci-offline@example.invalid'")
                .contains("BILLING_PACK_SYNC_ENABLED: 'false'")
                .contains("./mvnw -B -DskipTests dependency:go-offline")
                .contains(mavenRuntimeWarmup)
                .contains("ip netns add \"$NETNS\"")
                .contains("ip route | grep -q '^default'")
                .contains("socat TCP4-LISTEN:3306")
                .contains("python3 .github/scripts/run_with_ci_environment.py")
                .contains("< <(env -0)")
                .contains(isolatedVerification)
                .contains("'^[[:space:]]*@RealProviderTest[[:space:]]*$'")
                .contains("PROVIDER_CLASS=$(basename \"$PROVIDER_SOURCE\" .java)")
                .contains("Live-provider suite reports were produced during default verification")
                .contains("Maven/build failures before Surefire")
                .doesNotContain("secrets.OPENAI_API_KEY", "-Plive-provider-tests", "-DskipTests=true test",
                        "sudo -E ip netns exec");
        assertThat(workflow.indexOf(mavenRuntimeWarmup))
                .isLessThan(workflow.indexOf(isolatedVerification));
        assertThat(testProperties).contains("billing.pack-sync.enabled=false");
        assertThat(mysqlTestProperties).contains("billing.pack-sync.enabled=false");
    }

    @Test
    @DisplayName("CI diagnostics preserve full verification and post-merge runs")
    void ciDiagnostics_preserveVerificationAndPostMergeRuns() throws Exception {
        String workflow = Files.readString(projectDirectory().resolve(".github/workflows/ci.yml"));
        assertThat(workflow).contains("""
                on:
                  push:
                    branches: [ master, main ]
                  pull_request:
                    branches: [ master, main ]
                """.strip());
        assertThat(workflow)
                .contains("group: ${{ github.workflow }}-${{ github.event_name }}-${{ github.event.pull_request.number || github.run_id }}")
                .contains("cancel-in-progress: ${{ github.event_name == 'pull_request' }}");

        int verify = workflow.indexOf("- name: Verify backend offline release gate");
        int summary = workflow.indexOf("- name: Publish test timing summary");
        int artifact = workflow.indexOf("- name: Upload tested backend artifact");
        assertThat(verify).isGreaterThanOrEqualTo(0);
        assertThat(summary).isGreaterThan(verify);
        assertThat(artifact).isGreaterThan(summary);
        assertThat(workflow.substring(verify, summary))
                .contains("./mvnw -o -B -T 1C -DskipTests=false clean verify")
                .contains("-Dorg.slf4j.simpleLogger.showDateTime=true")
                .contains("TEST_EXIT_CODE=${PIPESTATUS[0]}")
                .contains("exit $TEST_EXIT_CODE")
                .contains("continue-on-error: false");
        assertThat(workflow.substring(summary, artifact))
                .contains("if: always() && !cancelled()\n")
                .doesNotContain("env.RESOURCE_DIAGNOSTICS")
                .contains("continue-on-error: true")
                .contains("python3 -B .github/scripts/summarize_tests.py")
                .contains("$GITHUB_STEP_SUMMARY");
        assertThat(workflow)
                .containsPattern("(?s)resource_diagnostics:\\s+description:[^\\n]+\\s+type: boolean\\s+default: false")
                .contains("RESOURCE_DIAGNOSTICS: ${{ inputs.resource_diagnostics && 'true' || 'false' }}");
        assertThat(workflow)
                .contains("- name: Summarize test resource evidence\n        if: always() && env.RESOURCE_DIAGNOSTICS == 'true'")
                .contains("- name: Upload CI resource diagnostics\n        if: always()\n")
                .contains("${{ runner.temp }}/quizmaker-resources.jsonl");
    }

    @Test
    @DisplayName("CI migration smoke check cannot populate Hibernate create-drop databases")
    @SuppressWarnings("unchecked")
    void ciMigrations_areIsolatedFromHibernateTestSchemas() throws Exception {
        var workflow = (Map<String, Object>) new Yaml().load(
                Files.readString(projectDirectory().resolve(".github/workflows/ci.yml")));
        var jobs = (Map<String, Object>) workflow.get("jobs");
        var build = (Map<String, Object>) jobs.get("build-and-test");
        var steps = (List<Map<String, Object>>) build.get("steps");
        String migrations = String.join("\n", steps.stream().map(step -> String.valueOf(step.get("run")))
                .filter(script -> script.contains("flyway:migrate")).toList());
        var jdbcCatalog = Pattern.compile("jdbc:mysql://[^/\\s]+/([A-Za-z0-9_]+)");
        var migrationCatalogs = jdbcCatalog.matcher(migrations).results().map(match -> match.group(1)).toList();
        assertThat(migrationCatalogs).as("Flyway must verify migrations in a dedicated catalog").isNotEmpty();
        for (String profile : List.of("test", "test-mysql")) {
            String properties = Files.readString(projectDirectory().resolve("src/test/resources/application-" + profile + ".properties"));
            var testCatalogs = jdbcCatalog.matcher(properties).results().map(match -> match.group(1)).toList();
            assertThat(testCatalogs).as("Datasource for profile %s", profile).isNotEmpty();
            assertThat(migrationCatalogs).as("Unmanaged Flyway FKs must not prevent Hibernate schema recreation")
                    .doesNotContainAnyElementsOf(testCatalogs);
        }
    }

    private Document readPom() throws Exception {
        Path pomPath = projectDirectory().resolve("pom.xml");
        assertThat(Files.isRegularFile(pomPath)).as("Maven project descriptor").isTrue();

        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        return factory.newDocumentBuilder().parse(pomPath.toFile());
    }

    private Path projectDirectory() {
        return Path.of(System.getProperty("maven.multiModuleProjectDirectory", System.getProperty("user.dir")));
    }

    private Optional<Element> findPlugin(Document document, String artifactId) {
        return findElementWithDirectChildText(document.getDocumentElement(), "plugin", "artifactId", artifactId);
    }

    private Optional<Element> findExecution(Document document, String executionId) {
        return findElementWithDirectChildText(document.getDocumentElement(), "execution", "id", executionId);
    }

    private String projectProperty(Document document, String propertyName) {
        NodeList properties = document.getDocumentElement().getElementsByTagName("properties");
        for (int index = 0; index < properties.getLength(); index++) {
            Element candidate = (Element) properties.item(index);
            if (candidate.getParentNode() == document.getDocumentElement()) {
                return directChildText(candidate, propertyName).orElseThrow();
            }
        }
        throw new AssertionError("Project properties element not found");
    }

    private Optional<Element> findElementWithDirectChildText(
            Element root,
            String elementName,
            String childName,
            String expectedText
    ) {
        NodeList candidates = root.getElementsByTagName(elementName);
        for (int index = 0; index < candidates.getLength(); index++) {
            Element candidate = (Element) candidates.item(index);
            if (directChildText(candidate, childName).filter(expectedText::equals).isPresent()) {
                return Optional.of(candidate);
            }
        }
        return Optional.empty();
    }

    private String textOfDescendant(Element root, String elementName) {
        return textOfDescendant(root, null, elementName);
    }

    private String textOfDescendant(Element root, String parentName, String elementName) {
        NodeList parents = parentName == null ? root.getElementsByTagName(elementName) : root.getElementsByTagName(parentName);
        if (parentName == null) {
            assertThat(parents.getLength()).as("%s element", elementName).isGreaterThan(0);
            return parents.item(0).getTextContent().trim();
        }

        assertThat(parents.getLength()).as("%s element", parentName).isGreaterThan(0);
        return directChildText((Element) parents.item(0), elementName).orElseThrow();
    }

    private Optional<String> directChildText(Element root, String childName) {
        NodeList children = root.getChildNodes();
        for (int index = 0; index < children.getLength(); index++) {
            Node child = children.item(index);
            if (child instanceof Element element && childName.equals(element.getTagName())) {
                return Optional.of(element.getTextContent().trim());
            }
        }
        return Optional.empty();
    }
}
