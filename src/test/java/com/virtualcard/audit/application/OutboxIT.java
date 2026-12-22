package com.virtualcard.audit.application;

import static com.virtualcard.common.domain.MoneyFixtures.eur;
import static com.virtualcard.jooq.Tables.OUTBOX_EVENT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;

import com.virtualcard.PostgresTestConfiguration;
import com.virtualcard.audit.application.port.out.OutboxStore;
import com.virtualcard.card.application.CardService;
import com.virtualcard.card.application.CreateCardCommand;
import com.virtualcard.card.domain.CardCreatedEvent;
import com.virtualcard.card.domain.CardNotFoundException;
import com.virtualcard.card.domain.CardType;
import com.virtualcard.jooq.tables.records.OutboxEventRecord;
import com.virtualcard.transaction.application.PaymentResult.Approved;
import com.virtualcard.transaction.application.PaymentResult.Declined;
import com.virtualcard.transaction.application.PaymentService;
import com.virtualcard.transaction.application.TransactionHistoryService;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.jooq.DSLContext;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.IllegalTransactionStateException;
import tools.jackson.databind.json.JsonMapper;

/** Not transactional, so commits and rollbacks are real. */
@SpringBootTest
@Import(PostgresTestConfiguration.class)
class OutboxIT {

    @Autowired
    private CardService cardService;

    @Autowired
    private TransactionHistoryService history;

    @Autowired
    private PaymentService payments;

    @Autowired
    private ApplicationEventPublisher events;

    @Autowired
    private DSLContext dsl;

    @Autowired
    private JsonMapper json;

    @MockitoSpyBean
    private OutboxStore outbox;

    private final String key = newKey();

    @Test
    void createdCardIsInTheOutboxAfterCommit() {
        UUID cardId = createCard("100.50");

        assertThat(outboxOf(cardId)).singleElement().satisfies(row -> {
            assertThat(row.getEventType()).isEqualTo("CardCreated");
            assertThat(row.getAggregateType()).isEqualTo("CARD");
            assertThat(row.getCreatedAt()).isNotNull();
            assertThat(row.getPublishedAt()).isNull();
            // The exact fields: no cardholder name
            assertPayload(row, "{\"cardId\":\"%s\",\"initialBalance\":100.50,\"currency\":\"EUR\",\"cardType\":\"STANDARD\"}".formatted(cardId));
        });
    }

    @Test
    void cardWithZeroBalanceIsInTheOutboxToo() {
        assertThat(outboxOf(createCard("0")))
                .extracting(OutboxEventRecord::getEventType)
                .containsExactly("CardCreated");
    }

    @Test
    void paymentsAreInTheOutboxInOrderIncludingDeclines() {
        UUID cardId = createCard("100.00");

        Approved spend = (Approved) payments.spend(cardId, eur("30.25"), newKey());
        Declined declined = (Declined) payments.spend(cardId, eur("1000.00"), newKey());
        Approved topUp = (Approved) payments.topUp(cardId, eur("5.00"), newKey());

        List<OutboxEventRecord> rows = outboxOf(cardId);
        assertThat(rows)
                .extracting(OutboxEventRecord::getEventType)
                .containsExactly("CardCreated", "TransactionRecorded", "TransactionRecorded", "TransactionRecorded");
        String payload = "{\"transactionId\":\"%s\",\"cardId\":\"%s\",\"type\":\"%s\",\"amount\":%s,"
                + "\"status\":\"%s\",\"declineReason\":%s,\"currency\":\"EUR\"}";
        assertPayload(
                rows.get(1),
                payload.formatted(spend.transaction().id(), cardId, "SPEND", "30.25", "SUCCESSFUL", "null"));
        assertPayload(
                rows.get(2),
                payload.formatted(
                        declined.transactionId(), cardId, "SPEND", "1000.00", "DECLINED", "\"INSUFFICIENT_FUNDS\""));
        assertPayload(
                rows.get(3),
                payload.formatted(topUp.transaction().id(), cardId, "TOP_UP", "5.00", "SUCCESSFUL", "null"));
    }

    @Test
    void replaysAndLostRacesAddNothing() throws Exception {
        UUID cardId = createCard("100.00");
        int threads = 10;
        CountDownLatch start = new CountDownLatch(1);
        try (ExecutorService executor = Executors.newFixedThreadPool(threads)) {
            List<Future<?>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                futures.add(executor.submit(() -> {
                    start.await();
                    return payments.spend(cardId, eur("10"), key);
                }));
            }
            start.countDown();
            for (Future<?> future : futures) {
                future.get(30, TimeUnit.SECONDS);
            }
        }
        payments.spend(cardId, eur("10"), key);

        assertThat(outboxOf(cardId))
                .extracting(OutboxEventRecord::getEventType)
                .containsExactly("CardCreated", "TransactionRecorded");
    }

    @Test
    void rollbackRemovesTheEvent() {
        UUID cardId = createCard("100.00");
        int before = dsl.fetchCount(OUTBOX_EVENT);
        // Too long for the idempotency key column, which is written after the outbox
        String tooLong = "k".repeat(256);

        assertThatExceptionOfType(DataIntegrityViolationException.class)
                .isThrownBy(() -> payments.spend(cardId, eur("10"), tooLong));
        assertThatExceptionOfType(DataIntegrityViolationException.class)
                .isThrownBy(() -> cardService.createCard(command("100.00"), tooLong));
        assertThatExceptionOfType(CardNotFoundException.class)
                .isThrownBy(() -> payments.spend(UUID.randomUUID(), eur("10"), newKey()));

        assertThat(dsl.fetchCount(OUTBOX_EVENT)).isEqualTo(before);
    }

    @Test
    void paymentIsRolledBackIfTheEventCannotBeWritten() {
        UUID cardId = createCard("100.00");
        IllegalStateException failure = new IllegalStateException("outbox unavailable");
        doThrow(failure).when(outbox).insert(any());

        assertThatThrownBy(() -> payments.spend(cardId, eur("10"), key)).isSameAs(failure);

        assertThat(cardService.getCard(cardId).balance()).isEqualTo(eur("100.00"));
        assertThat(history.list(cardId, 0, 10)).hasSize(1);
    }

    @Test
    void eventOutsideATransactionIsRejected() {
        UUID cardId = UUID.randomUUID();

        assertThatExceptionOfType(IllegalTransactionStateException.class)
                .isThrownBy(() -> events.publishEvent(new CardCreatedEvent(cardId, CardType.STANDARD, eur("10"), Instant.EPOCH)));

        assertThat(outboxOf(cardId)).isEmpty();
    }

    private void assertPayload(OutboxEventRecord row, String expected) {
        assertThat(json.readValue(row.getPayload().data(), Map.class)).isEqualTo(json.readValue(expected, Map.class));
    }

    private List<OutboxEventRecord> outboxOf(UUID cardId) {
        return dsl.selectFrom(OUTBOX_EVENT)
                .where(OUTBOX_EVENT.AGGREGATE_ID.eq(cardId))
                .orderBy(OUTBOX_EVENT.SEQUENCE_NUMBER)
                .fetch();
    }

    private UUID createCard(String balance) {
        return cardService.createCard(command(balance), newKey()).id();
    }

    private static CreateCardCommand command(String balance) {
        return new CreateCardCommand("Test Cardholder", CardType.STANDARD, eur(balance));
    }

    private static String newKey() {
        return UUID.randomUUID().toString();
    }
}
