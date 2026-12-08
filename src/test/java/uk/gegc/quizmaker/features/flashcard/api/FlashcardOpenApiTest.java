package uk.gegc.quizmaker.features.flashcard.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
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
import uk.gegc.quizmaker.features.attempt.api.AttemptOpenApiSchema;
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
    private static final UUID EDIT_CMD = UUID.fromString("22222222-2222-4222-8222-222222222222");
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

    @Test
    @WithMockUser
    void publishedSchemasAcceptNullableFieldsInActualHttpPayloads() throws Exception {
        var latest = new Card(CARD, 2, "Question", "Revised answer", null);
        var deck = new Deck(DECK, "Anatomy", 1, false);
        when(cards.createDeck(CMD, "Anatomy")).thenReturn(new Receipt(CMD, DECK, 1L, null, null));
        when(cards.editCard(EDIT_CMD, CARD, 1L, new Text("Question", "Revised answer", null)))
                .thenReturn(new Receipt(EDIT_CMD, null, null, CARD, 2L));
        when(cards.decks(false, null, 20)).thenReturn(new DeckPage(List.of(deck), null));
        when(cards.cards(null, 20)).thenReturn(new CardPage(List.of(latest), null));
        when(cards.entries(DECK, null, null, 20)).thenReturn(new EntryPage(1L, List.of(new Entry(1, latest)), null));
        when(cards.card(CARD, null)).thenReturn(latest);
        String edit = """
                {"commandId":"%s","expectedVersion":1,"content":{"front":"Question","back":"Revised answer","hint":null}}
                """.formatted(EDIT_CMD);
        var deckReceipt = json.readTree(mvc.perform(post(ROOT + "/decks").contentType("application/json").content(CREATE))
                .andExpect(status().isOk()).andExpect(jsonPath("$.commandId").value(CMD.toString()))
                .andReturn().getResponse().getContentAsString());
        var cardReceipt = json.readTree(mvc.perform(put(ROOT + "/cards/{cardId}", CARD).contentType("application/json").content(edit))
                .andExpect(status().isOk()).andExpect(jsonPath("$.commandId").value(EDIT_CMD.toString()))
                .andReturn().getResponse().getContentAsString());
        var decks = doc(ROOT + "/decks");
        var library = doc(ROOT + "/cards");
        var entries = doc(ROOT + "/decks/" + DECK + "/cards");
        var card = doc(ROOT + "/cards/" + CARD);
        assertThat(deckReceipt.path("cardId").isNull() && deckReceipt.path("cardVersion").isNull()).isTrue();
        assertThat(cardReceipt.path("deckId").isNull() && cardReceipt.path("deckVersion").isNull()).isTrue();
        assertThat(decks.path("next").isNull() && library.path("next").isNull() && entries.path("nextPosition").isNull()).isTrue();
        assertThat(card.path("hint").isNull()).isTrue();

        for (String path : List.of("/v3/api-docs/flashcards", "/v3/api-docs")) {
            JsonNode spec = doc(path);
            JsonNode editOperation = spec.path("paths").path(ROOT + "/cards/{cardId}").path("put");
            JsonNode inputSchema = editOperation.at("/requestBody/content/application~1json/schema");
            assertThat(AttemptOpenApiSchema.matches(spec, inputSchema, json.readTree(edit))).isTrue();
            assertThat(AttemptOpenApiSchema.matches(spec, inputSchema, json.readTree(edit.replace("null", "false")))).isFalse();
            assertResponseSchema(spec, "/decks", "post", deckReceipt);
            assertResponseSchema(spec, "/cards/{cardId}", "put", cardReceipt);
            assertResponseSchema(spec, "/decks", "get", decks);
            assertResponseSchema(spec, "/cards", "get", library);
            assertResponseSchema(spec, "/decks/{deckId}/cards", "get", entries);
            assertResponseSchema(spec, "/cards/{cardId}", "get", card);
        }
    }

    @Test
    @WithMockUser
    void documentedInputConstraintsRejectTheSameRequestsAsMvc() throws Exception {
        record Case(HttpMethod method, String path, String valid, String invalid, Object... ids) {}
        String change = """
                {"commandId":"11111111-1111-4111-8111-111111111111","expectedVersion":1}
                """;
        String rename = change.replace("}", ",\"title\":\"Anatomy\"}");
        String save = change.replace("}", ",\"content\":{\"front\":\"Question\",\"back\":\"Answer\"}}");
        String move = change.replace("}", ",\"position\":1}");
        List<Case> cases = List.of(
                new Case(HttpMethod.POST, "/decks", CREATE, CREATE.replace("}", ",\"color\":\"blue\"}")),
                new Case(HttpMethod.PATCH, "/decks/{deckId}", rename, rename.replace("Version\":1", "Version\":0"), DECK),
                new Case(HttpMethod.POST, "/decks/{deckId}/archive", change, change.replace("Version\":1", "Version\":0"), DECK),
                new Case(HttpMethod.PUT, "/cards/{cardId}", save, save.replace("Version\":1", "Version\":0"), CARD),
                new Case(HttpMethod.PUT, "/cards/{cardId}", save, save.replace("\"Answer\"", "\"Answer\",\"color\":\"blue\""), CARD),
                new Case(HttpMethod.POST, "/decks/{deckId}/cards/{cardId}/move", move,
                        move.replace("position\":1", "position\":0"), DECK, CARD),
                new Case(HttpMethod.POST, "/decks/{deckId}/cards/{cardId}/move", move,
                        move.replace("Version\":1", "Version\":0"), DECK, CARD));
        var specs = List.of(doc("/v3/api-docs/flashcards"), doc("/v3/api-docs"));
        for (var example : cases) {
            for (var spec : specs) {
                var schema = spec.path("paths").path(ROOT + example.path())
                        .path(example.method().name().toLowerCase(java.util.Locale.ROOT))
                        .at("/requestBody/content/application~1json/schema");
                assertThat(AttemptOpenApiSchema.matches(spec, schema, json.readTree(example.valid())))
                        .as("%s %s accepts the positive control", example.method(), example.path()).isTrue();
                assertThat(AttemptOpenApiSchema.matches(spec, schema, json.readTree(example.invalid())))
                        .as("%s %s rejects %s", example.method(), example.path(), example.invalid()).isFalse();
            }
            mvc.perform(request(example.method(), ROOT + example.path(), example.ids())
                            .contentType("application/json").content(example.invalid()))
                    .andExpect(status().isBadRequest());
        }
        verifyNoInteractions(cards);
    }

    private static void assertResponseSchema(JsonNode spec, String path, String method, JsonNode actual) {
        var schema = spec.path("paths").path(ROOT + path).path(method).at("/responses/200/content/application~1json/schema");
        assertThat(AttemptOpenApiSchema.matches(spec, schema, actual)).as("%s %s 200 response matches OpenAPI", method, path).isTrue();
    }

    private JsonNode doc(String path) throws Exception {
        return json.readTree(mvc.perform(get(path)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
    }
}
