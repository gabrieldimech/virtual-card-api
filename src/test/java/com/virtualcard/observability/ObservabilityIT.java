package com.virtualcard.observability;

import static com.virtualcard.jooq.Tables.CARD;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.virtualcard.PostgresTestConfiguration;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.assertj.core.util.Throwables;
import org.jooq.DSLContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Checks what operators see: log lines, request ids and the Prometheus endpoint. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(PostgresTestConfiguration.class)
@ExtendWith(OutputCaptureExtension.class)
class ObservabilityIT {

    @LocalServerPort
    private int port;

    @Autowired
    private MeterRegistry meters;

    @Autowired
    private DSLContext dsl;

    @Autowired
    private JsonMapper json;

    private final String name = "Secret " + UUID.randomUUID();
    private final String requestId = UUID.randomUUID().toString();

    private RestClient client;

    @BeforeEach
    void createClient() {
        client = RestClient.builder()
                .baseUrl("http://localhost:" + port)
                .defaultStatusHandler(HttpStatusCode::isError, (request, response) -> {})
                .build();
    }

    @Test
    void countsCommittedWorkOnceAndExposesItToPrometheus() {
        double created = count("cards.created");
        double approved = count("card.transactions", "type", "SPEND", "status", "SUCCESSFUL", "reason", "NONE");
        double declined =
                count("card.transactions", "type", "SPEND", "status", "DECLINED", "reason", "INSUFFICIENT_FUNDS");
        double replays = count("idempotent.replays", "operation", "SPEND");

        String card = createCard();
        String key = newKey();
        assertThat(spend(card, key, 10).getStatusCode().value()).isEqualTo(201);
        assertThat(spend(card, key, 10).getStatusCode().value()).isEqualTo(201);
        assertThat(spend(card, newKey(), 1000).getStatusCode().value()).isEqualTo(422);
        assertThat(spend("/api/v1/cards/" + UUID.randomUUID(), newKey(), 1)
                        .getStatusCode()
                        .value())
                .isEqualTo(404);

        assertThat(count("cards.created")).isEqualTo(created + 1);
        assertThat(count("card.transactions", "type", "SPEND", "status", "SUCCESSFUL", "reason", "NONE"))
                .isEqualTo(approved + 1);
        assertThat(count("card.transactions", "type", "SPEND", "status", "DECLINED", "reason", "INSUFFICIENT_FUNDS"))
                .isEqualTo(declined + 1);
        assertThat(count("idempotent.replays", "operation", "SPEND")).isEqualTo(replays + 1);

        String scrape =
                client.get().uri("/actuator/prometheus").retrieve().body(String.class);
        // Prometheus reserves the _created suffix, so cards.created is exported as cards_total
        assertThat(scrape)
                .contains("\ncards_total ")
                .contains("card_transactions_total{")
                .contains("card_transaction_duration_seconds_count{")
                .contains("idempotent_replays_total{");
    }

    @Test
    void logsOutcomesAsJsonWithTheRequestIdAndNoCardholderName(CapturedOutput output) {
        String card = createCard();
        String key = newKey();
        spend(card, key, 10);
        spend(card, key, 10);
        spend(card, key, 11);
        spend(card, newKey(), 1000);
        setStatus(card, "CLOSED");
        ResponseEntity<JsonNode> refused = setStatus(card, "ACTIVE");
        assertThat(refused.getHeaders().getFirst("X-Request-Id")).isEqualTo(requestId);

        List<String> messages = output.getOut()
                .lines()
                .filter(line -> line.startsWith("{") && line.contains(requestId))
                .map(json::readTree)
                .filter(line -> requestId.equals(line.path("requestId").asString()))
                .map(line -> line.get("message").asString())
                .toList();
        String cardId = card.substring(card.lastIndexOf('/') + 1);
        assertThat(messages).satisfiesExactly(
                message -> assertThat(message).startsWith("Card created: cardId=" + cardId),
                message -> assertThat(message)
                        .startsWith("Payment recorded: cardId=" + cardId)
                        .endsWith("type=SPEND amount=10.00 currency=EUR status=SUCCESSFUL reason=NONE"),
                message -> assertThat(message).startsWith("Idempotent replay: operation=SPEND"),
                message -> assertThat(message).startsWith("Idempotency key conflict: operation=SPEND"),
                message -> assertThat(message)
                        .startsWith("Payment recorded: cardId=" + cardId)
                        .endsWith("type=SPEND amount=1000.00 currency=EUR status=DECLINED reason=INSUFFICIENT_FUNDS"),
                message -> assertThat(message)
                        .isEqualTo("Status change refused: cardId=" + cardId + " from=CLOSED to=ACTIVE"));
        assertThat(output.getAll()).doesNotContain(name);
    }

    @Test
    void databaseErrorsDoNotQuoteTheCardholderName() {
        String card = createCard();
        UUID cardId = UUID.fromString(card.substring(card.lastIndexOf('/') + 1));

        // Violates a CHECK constraint, for which PostgreSQL's error detail would contain the whole row
        Throwable error = catchThrowable(() -> dsl.update(CARD)
                .set(CARD.BALANCE, new BigDecimal("-1.00"))
                .where(CARD.ID.eq(cardId))
                .execute());

        assertThat(error).hasStackTraceContaining("ck_card_balance_not_negative");
        assertThat(Throwables.getStackTrace(error)).doesNotContain(name);
    }

    private double count(String meter, String... tags) {
        Counter counter = meters.find(meter).tags(tags).counter();
        return counter == null ? 0 : counter.count();
    }

    private String createCard() {
        return post("/api/v1/cards", newKey(), Map.of("cardholderName", name, "initialBalance", 100))
                .getHeaders()
                .getLocation()
                .getPath();
    }

    private ResponseEntity<JsonNode> spend(String card, String key, int amount) {
        return post(card + "/spend", key, Map.of("amount", amount, "currency", "EUR"));
    }

    private ResponseEntity<JsonNode> setStatus(String card, String status) {
        return client.patch()
                .uri(card + "/status")
                .header("X-Request-Id", requestId)
                .body(Map.of("status", status))
                .retrieve()
                .toEntity(JsonNode.class);
    }

    private ResponseEntity<JsonNode> post(String path, String key, Map<String, Object> body) {
        return client.post()
                .uri(path)
                .header("Idempotency-Key", key)
                .header("X-Request-Id", requestId)
                .body(body)
                .retrieve()
                .toEntity(JsonNode.class);
    }

    private static String newKey() {
        return UUID.randomUUID().toString();
    }
}
