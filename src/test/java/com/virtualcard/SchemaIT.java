package com.virtualcard;

import static com.virtualcard.jooq.Tables.AUDIT_LOG;
import static com.virtualcard.jooq.Tables.CARD;
import static com.virtualcard.jooq.Tables.CARD_TRANSACTION;
import static com.virtualcard.jooq.Tables.IDEMPOTENCY_KEY;
import static com.virtualcard.jooq.Tables.OUTBOX_EVENT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationInfo;
import org.jooq.DSLContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;

/**
 * Not transactional on purpose: PostgreSQL aborts a transaction after an error, so the checks that a row
 * survived a rejected change need their own transaction. Each test uses fresh ids instead of cleaning up.
 */
@SpringBootTest
@Import(PostgresTestConfiguration.class)
class SchemaIT {

    @Autowired
    private DSLContext dsl;

    @Autowired
    private Flyway flyway;

    @Test
    void migrationsApply() {
        assertThat(flyway.info().applied())
                .extracting(MigrationInfo::getScript)
                .contains("V1__init.sql", "V2__outbox_and_audit_log.sql", "V3__outbox_order_per_aggregate.sql",
                        "V4__card_expiry.sql", "V5__currency.sql", "V6__card_type.sql");
        assertThat(flyway.info().pending()).isEmpty();

        assertThat(dsl.fetchCount(CARD)).isNotNegative();
        assertThat(dsl.fetchCount(CARD_TRANSACTION)).isNotNegative();
        assertThat(dsl.fetchCount(IDEMPOTENCY_KEY)).isNotNegative();
        assertThat(dsl.fetchCount(OUTBOX_EVENT)).isNotNegative();
        assertThat(dsl.fetchCount(AUDIT_LOG)).isNotNegative();
    }

    @Test
    void rejectsInsertWithNegativeBalance() {
        assertThatThrownBy(() -> insertCard("-0.01"))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("ck_card_balance_not_negative");
    }

    @Test
    void rejectsUpdateThatTakesBalanceBelowZero() {
        UUID cardId = insertCard("10.00");

        assertThatThrownBy(() -> dsl.update(CARD)
                        .set(CARD.BALANCE, CARD.BALANCE.minus(new BigDecimal("10.01")))
                        .where(CARD.ID.eq(cardId))
                        .execute())
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("ck_card_balance_not_negative");

        assertThat(dsl.fetchValue(CARD.BALANCE, CARD.ID.eq(cardId))).isEqualByComparingTo("10.00");
    }

    @ParameterizedTest
    @ValueSource(strings = {"0.00", "-5.00"})
    void rejectsTransactionAmountThatIsNotPositive(String amount) {
        UUID cardId = insertCard("10.00");

        assertThatThrownBy(() -> insertTransaction(cardId, amount))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("ck_card_transaction_amount_positive");
    }

    @Test
    void rejectsUpdateOfTransaction() {
        UUID transactionId = insertTransaction(insertCard("10.00"), "10.00");

        assertThatThrownBy(() -> dsl.update(CARD_TRANSACTION)
                        .set(CARD_TRANSACTION.AMOUNT, new BigDecimal("99.00"))
                        .where(CARD_TRANSACTION.ID.eq(transactionId))
                        .execute())
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("card_transaction is append-only: UPDATE is not allowed");

        assertThat(dsl.fetchValue(CARD_TRANSACTION.AMOUNT, CARD_TRANSACTION.ID.eq(transactionId)))
                .isEqualByComparingTo("10.00");
    }

    @Test
    void rejectsDeleteOfTransaction() {
        UUID transactionId = insertTransaction(insertCard("10.00"), "10.00");

        assertThatThrownBy(() -> dsl.deleteFrom(CARD_TRANSACTION)
                        .where(CARD_TRANSACTION.ID.eq(transactionId))
                        .execute())
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("card_transaction is append-only: DELETE is not allowed");

        assertThat(dsl.fetchExists(CARD_TRANSACTION, CARD_TRANSACTION.ID.eq(transactionId))).isTrue();
    }

    @Test
    void currencyIsRequiredAndLimitedToTheSupportedCodes() {
        assertThatThrownBy(() -> insertCard("10.00", "JPY"))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("ck_card_currency");
        assertThatThrownBy(() -> dsl.insertInto(CARD)
                        .set(CARD.ID, UUID.randomUUID())
                        .set(CARD.CARDHOLDER_NAME, "Test Cardholder")
                        .set(CARD.BALANCE, BigDecimal.TEN)
                        .set(CARD.TYPE, "STANDARD")
                        .set(CARD.STATUS, "ACTIVE")
                        .set(CARD.EXPIRES_AT, OffsetDateTime.now().plusYears(1))
                        .execute())
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("currency");

        UUID cardId = insertCard("10.00");
        assertThatThrownBy(() -> insertTransaction(cardId, "1.00", "DECLINED", "JPY"))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("ck_card_transaction_currency");
    }

    @Test
    void cardTypeIsLimitedToTheKnownTypes() {
        assertThat(insertCard("10.00", "EUR", "SINGLE_USE")).isNotNull();
        assertThatThrownBy(() -> insertCard("10.00", "EUR", "GIFT"))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("ck_card_type");
    }

    @Test
    void rejectsSuccessfulTransactionInAnotherCurrencyThanTheCard() {
        UUID cardId = insertCard("10.00", "USD");

        assertThatThrownBy(() -> insertTransaction(cardId, "1.00", "SUCCESSFUL", "EUR"))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("is in EUR, but its card is not");

        insertTransaction(cardId, "1.00", "SUCCESSFUL", "USD");
        // A decline moves no money, so it keeps the currency that was asked for
        insertTransaction(cardId, "1.00", "DECLINED", "EUR");
        assertThat(dsl.fetchCount(CARD_TRANSACTION, CARD_TRANSACTION.CARD_ID.eq(cardId))).isEqualTo(2);
    }

    private UUID insertCard(String balance) {
        return insertCard(balance, "EUR");
    }

    private UUID insertCard(String balance, String currency) {
        return insertCard(balance, currency, "STANDARD");
    }

    private UUID insertCard(String balance, String currency, String type) {
        UUID id = UUID.randomUUID();
        dsl.insertInto(CARD)
                .set(CARD.ID, id)
                .set(CARD.CARDHOLDER_NAME, "Test Cardholder")
                .set(CARD.BALANCE, new BigDecimal(balance))
                .set(CARD.CURRENCY, currency)
                .set(CARD.TYPE, type)
                .set(CARD.STATUS, "ACTIVE")
                .set(CARD.EXPIRES_AT, OffsetDateTime.now().plusYears(1))
                .execute();
        return id;
    }

    private UUID insertTransaction(UUID cardId, String amount) {
        return insertTransaction(cardId, amount, "SUCCESSFUL", "EUR");
    }

    private UUID insertTransaction(UUID cardId, String amount, String status, String currency) {
        UUID id = UUID.randomUUID();
        dsl.insertInto(CARD_TRANSACTION)
                .set(CARD_TRANSACTION.ID, id)
                .set(CARD_TRANSACTION.CARD_ID, cardId)
                .set(CARD_TRANSACTION.TYPE, "INITIAL_LOAD")
                .set(CARD_TRANSACTION.AMOUNT, new BigDecimal(amount))
                .set(CARD_TRANSACTION.STATUS, status)
                .set(CARD_TRANSACTION.DECLINE_REASON, status.equals("DECLINED") ? "CURRENCY_MISMATCH" : null)
                .set(CARD_TRANSACTION.CURRENCY, currency)
                .execute();
        return id;
    }
}
