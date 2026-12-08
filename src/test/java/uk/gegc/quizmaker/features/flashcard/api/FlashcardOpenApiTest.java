package uk.gegc.quizmaker.features.flashcard.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springdoc.core.configuration.SpringDocConfiguration;
import org.springdoc.core.properties.SpringDocConfigProperties;
import org.springdoc.webmvc.core.configuration.MultipleOpenApiSupportConfiguration;
import org.springdoc.webmvc.core.configuration.SpringDocWebMvcConfiguration;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Import;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.cors.CorsConfigurationSource;
import uk.gegc.quizmaker.features.auth.application.AuthSessionMetricsService;
import uk.gegc.quizmaker.features.auth.application.AuthSessionService;
import uk.gegc.quizmaker.features.auth.infra.security.*;
import uk.gegc.quizmaker.features.flashcard.application.FlashcardService;
import uk.gegc.quizmaker.features.flashcard.domain.Flashcards.*;
import uk.gegc.quizmaker.shared.api.docs.ApiDiscoveryController;
import uk.gegc.quizmaker.shared.api.docs.ApiDocumentationService;
import uk.gegc.quizmaker.shared.config.OpenApiConfig;
import uk.gegc.quizmaker.shared.config.OpenApiGroupConfig;
import uk.gegc.quizmaker.shared.config.SecurityConfig;
import uk.gegc.quizmaker.shared.util.TrustedProxyUtil;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(controllers = {FlashcardController.class, ApiDiscoveryController.class})
@Import({SecurityConfig.class, FlashcardErrors.class, FlashcardJsonConfig.class, OpenApiConfig.class, OpenApiGroupConfig.class,
        ApiDocumentationService.class, SpringDocConfiguration.class, SpringDocWebMvcConfiguration.class,
        MultipleOpenApiSupportConfiguration.class, FlashcardOpenApiTest.Docs.class})
class FlashcardOpenApiTest {
    @TestConfiguration(proxyBeanMethods = false)
    @EnableConfigurationProperties(SpringDocConfigProperties.class)
    static class Docs {}

    private static final String ROOT = "/api/v1/flashcards";
    private static final UUID CMD = UUID.fromString("11111111-1111-4111-8111-111111111111");
    private static final UUID DECK = UUID.randomUUID();
    private static final UUID CARD = UUID.randomUUID();
    private static final String CREATE = """
            {"commandId":"11111111-1111-4111-8111-111111111111","title":"Anatomy"}
            """;

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @MockitoBean FlashcardService cards;
    @MockitoBean AuthSessionService sessions;
    @MockitoBean AuthSessionMetricsService metrics;
    @MockitoBean(name = "corsConfigurationSource") CorsConfigurationSource cors;
    @MockitoBean TrustedProxyUtil proxy;
    @MockitoBean CustomOAuth2UserService oauthUsers;
    @MockitoBean OAuth2AuthenticationSuccessHandler oauthSuccess;
    @MockitoBean OAuth2AuthenticationFailureHandler oauthFailure;
    @MockitoBean OAuth2LoginAuthorizationRequestResolver oauthResolver;
    @MockitoBean OAuth2AuthorizationRequestContextRepository oauthRequests;

    @Test
    void requiresAuthenticationBeforeReadingOrWriting() throws Exception {
        mvc.perform(get(ROOT + "/cards/{cardId}", CARD)).andExpect(status().isUnauthorized());
        mvc.perform(post(ROOT + "/decks").contentType("application/json").content(CREATE)).andExpect(status().isUnauthorized());
        verifyNoInteractions(cards);
    }

    @Test
    @WithMockUser
    void readsArePrivateAndResourceDenialHasNoReasonOrPrivateData() throws Exception {
        when(cards.card(CARD, 1L)).thenReturn(new Card(CARD, 1, "Question", "Answer", null));
        mvc.perform(get(ROOT + "/cards/{cardId}", CARD).param("version", "1"))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", containsString("no-store")))
                .andExpect(header().string("Cache-Control", containsString("private")))
                .andExpect(jsonPath("$.back").value("Answer")).andExpect(jsonPath("$.version").value(1));
        when(cards.card(CARD, null)).thenThrow(new Failure(Failure.Reason.MISSING));
        mvc.perform(get(ROOT + "/cards/{cardId}", CARD)).andExpect(status().isNotFound())
                .andExpect(content().contentTypeCompatibleWith("application/problem+json"))
                .andExpect(jsonPath("$.detail").value("The flashcard resource is unavailable."));
    }

    @Test
    @WithMockUser
    void validatesStrictJsonAndPaginationBeforeDispatch() throws Exception {
        for (String body : List.of(CREATE + "{}", CREATE.replace("\"Anatomy\"", "42"),
                CREATE.replace("\"Anatomy\"", "\"secret-input\",\"ownerId\":\"another\""),
                CREATE.replace("\"Anatomy\"", "\"secret-input\",\"title\":\"another\""),
                CREATE.replace("Anatomy", " "), "null")) {
            mvc.perform(post(ROOT + "/decks").contentType("application/json").content(body))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.detail").value("Invalid flashcard input."));
        }
        mvc.perform(get(ROOT + "/decks").param("limit", "101")).andExpect(status().isBadRequest());
        verifyNoInteractions(cards);
    }

    @Test
    @WithMockUser
    void discoveryAndFullSpecPublishNamedSchemasAndExecutableInputs() throws Exception {
        var grouped = doc("/v3/api-docs/flashcards");
        var full = doc("/v3/api-docs");
        var paths = grouped.path("paths");
        List<String> operationIds = new ArrayList<>();
        paths.fields().forEachRemaining(entry -> {
            assertThat(entry.getKey()).startsWith(ROOT);
            assertThat(full.path("paths").has(entry.getKey())).isTrue();
            entry.getValue().forEach(operation -> {
                operationIds.add(operation.path("operationId").asText());
                assertThat(operation.at("/responses/200/content/application~1json/schema/$ref").asText())
                        .startsWith("#/components/schemas/Flashcard");
                assertThat(operation.at("/responses/404/content/application~1problem+json/schema/$ref").asText())
                        .endsWith("/ProblemDetail");
                assertThat(operation.path("security").toString()).contains("bearerAuth");
            });
        });
        assertThat(operationIds).hasSize(13).doesNotHaveDuplicates().contains("moveFlashcard", "archiveFlashcardDeck");
        var schemas = grouped.at("/components/schemas");
        assertThat(schemas.at("/FlashcardDeckEntryPage/properties/items/items/$ref").asText())
                .endsWith("/FlashcardDeckEntry");
        assertThat(schemas.at("/FlashcardContentInput/properties/front/maxLength").asInt()).isEqualTo(10_000);
        assertThat(schemas.at("/FlashcardContentInput/required").toString()).contains("front", "back").doesNotContain("hint");
        assertThat(schemas.at("/CreateFlashcardDeckRequest/properties/title/example").asText()).isEqualTo("Anatomy");
        when(cards.createDeck(CMD, "Anatomy")).thenReturn(new Receipt(CMD, DECK, 1L, null, null));
        mvc.perform(post(ROOT + "/decks").contentType("application/json").content(CREATE))
                .andExpect(status().isOk()).andExpect(jsonPath("$.deckId").value(DECK.toString()));
        mvc.perform(get("/api/v1/api-summary")).andExpect(status().isOk())
                .andExpect(content().string(containsString("/v3/api-docs/flashcards")));
    }

    private JsonNode doc(String path) throws Exception {
        return json.readTree(mvc.perform(get(path)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
    }
}
