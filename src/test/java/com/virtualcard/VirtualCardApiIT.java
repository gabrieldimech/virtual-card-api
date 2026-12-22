package com.virtualcard;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;

/** Exercises the running application over HTTP. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(PostgresTestConfiguration.class)
class VirtualCardApiIT {

    @LocalServerPort
    private int port;

    private RestClient client;

    @BeforeEach
    void createClient() {
        client = RestClient.builder()
                .baseUrl("http://localhost:" + port)
                .defaultStatusHandler(HttpStatusCode::isError, (request, response) -> {})
                .build();
    }

    @Test
    void cardLifecycle() {
        // Create
        ResponseEntity<JsonNode> created =
                post("/api/v1/cards", newKey(), Map.of("cardholderName", "Test Cardholder", "initialBalance", 100));
        assertThat(created.getStatusCode().value()).isEqualTo(201);
        String card = created.getHeaders().getLocation().getPath();
        assertThat(card).isEqualTo("/api/v1/cards/" + created.getBody().get("id").asString());
        assertBalance(card, "100.00");

        // Spend
        String spendKey = newKey();
        ResponseEntity<JsonNode> spend = post(card + "/spend", spendKey, Map.of("amount", 30.25, "currency", "EUR"));
        assertThat(spend.getStatusCode().value()).isEqualTo(201);
        assertThat(spend.getBody().get("newBalance").decimalValue()).isEqualByComparingTo("69.75");

        // Top up
        ResponseEntity<JsonNode> topUp = post(card + "/top-ups", newKey(), Map.of("amount", 10, "currency", "EUR"));
        assertThat(topUp.getStatusCode().value()).isEqualTo(201);
        assertBalance(card, "79.75");

        // Decline
        String declineKey = newKey();
        ResponseEntity<JsonNode> declined = post(card + "/spend", declineKey, Map.of("amount", 79.76, "currency", "EUR"));
        assertDeclined(declined, "INSUFFICIENT_FUNDS");
        assertBalance(card, "79.75");

        // A payment in another currency is declined too: there are no exchange rates
        assertThat(created.getBody().get("currency").asString()).isEqualTo("EUR");
        assertDeclined(post(card + "/spend", newKey(), Map.of("amount", 1, "currency", "USD")), "CURRENCY_MISMATCH");
        assertBalance(card, "79.75");

        // Replay: same responses, nothing charged
        ResponseEntity<JsonNode> spendReplay = post(card + "/spend", spendKey, Map.of("amount", 30.25, "currency", "EUR"));
        assertThat(spendReplay.getStatusCode().value()).isEqualTo(201);
        assertThat(spendReplay.getBody()).isEqualTo(spend.getBody());
        ResponseEntity<JsonNode> declineReplay = post(card + "/spend", declineKey, Map.of("amount", 79.76, "currency", "EUR"));
        assertThat(declineReplay.getStatusCode().value()).isEqualTo(422);
        assertThat(declineReplay.getBody()).isEqualTo(declined.getBody());
        assertThat(post(card + "/spend", spendKey, Map.of("amount", 1, "currency", "EUR"))
                        .getStatusCode()
                        .value())
                .isEqualTo(409);
        assertBalance(card, "79.75");

        // Block, then spend and top-up are declined
        assertStatusChange(card, "BLOCKED", 200);
        assertDeclined(post(card + "/spend", newKey(), Map.of("amount", 1, "currency", "EUR")), "CARD_NOT_ACTIVE");
        assertDeclined(post(card + "/top-ups", newKey(), Map.of("amount", 1, "currency", "EUR")), "CARD_NOT_ACTIVE");

        // Unblock, then spending works again
        assertStatusChange(card, "ACTIVE", 200);
        assertThat(post(card + "/spend", newKey(), Map.of("amount", 9.75, "currency", "EUR"))
                        .getStatusCode()
                        .value())
                .isEqualTo(201);
        assertBalance(card, "70.00");

        // Close is final
        assertStatusChange(card, "CLOSED", 200);
        assertStatusChange(card, "CLOSED", 200);
        assertStatusChange(card, "ACTIVE", 409);

        // History, newest first
        JsonNode history = get(card + "/transactions").getBody().get("items");
        assertThat(history.valueStream()
                        .map(row -> row.get("type").asString() + " " + row.get("status").asString())
                        .toList())
                .containsExactly(
                        "SPEND SUCCESSFUL",
                        "TOP_UP DECLINED",
                        "SPEND DECLINED",
                        "SPEND DECLINED",
                        "SPEND DECLINED",
                        "TOP_UP SUCCESSFUL",
                        "SPEND SUCCESSFUL",
                        "INITIAL_LOAD SUCCESSFUL");
        assertThat(get(card + "/transactions?page=1&size=5").getBody().get("items").size())
                .isEqualTo(3);
    }

    @Test
    void singleUseCardPaysOnceThenCloses() {
        ResponseEntity<JsonNode> created = post(
                "/api/v1/cards",
                newKey(),
                Map.of("cardholderName", "Test Cardholder", "initialBalance", 50, "type", "SINGLE_USE"));
        assertThat(created.getStatusCode().value()).isEqualTo(201);
        assertThat(created.getBody().get("type").asString()).isEqualTo("SINGLE_USE");
        String card = created.getHeaders().getLocation().getPath();

        assertDeclined(post(card + "/top-ups", newKey(), Map.of("amount", 1, "currency", "EUR")), "TOP_UP_NOT_ALLOWED");
        assertThat(post(card + "/spend", newKey(), Map.of("amount", 20, "currency", "EUR"))
                        .getStatusCode()
                        .value())
                .isEqualTo(201);
        assertDeclined(post(card + "/spend", newKey(), Map.of("amount", 1, "currency", "EUR")), "CARD_NOT_ACTIVE");

        assertThat(get(card).getBody().get("status").asString()).isEqualTo("CLOSED");
        assertBalance(card, "30.00");
    }

    @Test
    void unknownCardIs404Everywhere() {
        String card = "/api/v1/cards/" + UUID.randomUUID();

        assertThat(get(card).getStatusCode().value()).isEqualTo(404);
        assertThat(get(card + "/transactions").getStatusCode().value()).isEqualTo(404);
        assertThat(post(card + "/spend", newKey(), Map.of("amount", 1, "currency", "EUR"))
                        .getStatusCode()
                        .value())
                .isEqualTo(404);
        assertThat(post(card + "/top-ups", newKey(), Map.of("amount", 1, "currency", "EUR"))
                        .getStatusCode()
                        .value())
                .isEqualTo(404);
        assertStatusChange(card, "BLOCKED", 404);
    }

    @Test
    void publishesOpenApiDocumentation() {
        ResponseEntity<JsonNode> docs = get("/v3/api-docs");

        assertThat(docs.getStatusCode().value()).isEqualTo(200);
        JsonNode paths = docs.getBody().get("paths");
        assertThat(paths.propertyNames())
                .containsExactlyInAnyOrder(
                        "/api/v1/cards",
                        "/api/v1/cards/{cardId}",
                        "/api/v1/cards/{cardId}/status",
                        "/api/v1/cards/{cardId}/spend",
                        "/api/v1/cards/{cardId}/top-ups",
                        "/api/v1/cards/{cardId}/transactions");
        assertThat(paths.get("/api/v1/cards/{cardId}/spend")
                        .get("post")
                        .get("responses")
                        .propertyNames())
                .contains("201", "422");
        assertThat(client.get()
                        .uri("/swagger-ui/index.html")
                        .retrieve()
                        .toBodilessEntity()
                        .getStatusCode()
                        .value())
                .isEqualTo(200);
    }

    private void assertBalance(String card, String expected) {
        assertThat(get(card).getBody().get("balance").decimalValue()).isEqualByComparingTo(expected);
    }

    private void assertStatusChange(String card, String status, int expectedHttpStatus) {
        ResponseEntity<JsonNode> response = client.patch()
                .uri(card + "/status")
                .body(Map.of("status", status))
                .retrieve()
                .toEntity(JsonNode.class);
        assertThat(response.getStatusCode().value()).isEqualTo(expectedHttpStatus);
    }

    private static void assertDeclined(ResponseEntity<JsonNode> response, String reason) {
        assertThat(response.getStatusCode().value()).isEqualTo(422);
        assertThat(response.getHeaders().getContentType()).hasToString("application/problem+json");
        assertThat(response.getBody().get("declineReason").asString()).isEqualTo(reason);
        assertThat(response.getBody().get("transactionId").asString()).isNotBlank();
    }

    private ResponseEntity<JsonNode> get(String path) {
        return client.get().uri(path).retrieve().toEntity(JsonNode.class);
    }

    private ResponseEntity<JsonNode> post(String path, String key, Map<String, Object> body) {
        return client.post()
                .uri(path)
                .header("Idempotency-Key", key)
                .body(body)
                .retrieve()
                .toEntity(JsonNode.class);
    }

    private static String newKey() {
        return UUID.randomUUID().toString();
    }
}
