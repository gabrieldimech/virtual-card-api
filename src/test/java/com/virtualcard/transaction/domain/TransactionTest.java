package com.virtualcard.transaction.domain;

import static com.virtualcard.common.domain.MoneyFixtures.eur;
import static com.virtualcard.transaction.domain.TransactionStatus.DECLINED;
import static com.virtualcard.transaction.domain.TransactionStatus.SUCCESSFUL;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import com.virtualcard.card.domain.DeclineReason;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

class TransactionTest {

    @ParameterizedTest
    @EnumSource(TransactionType.class)
    void createsSuccessfulTransactionOfEveryType(TransactionType type) {
        Transaction transaction = transaction(type, "10", SUCCESSFUL, null);

        assertThat(transaction.type()).isEqualTo(type);
        assertThat(transaction.amount()).isEqualTo(eur("10.00"));
        assertThat(transaction.declineReason()).isNull();
    }

    @ParameterizedTest
    @EnumSource(DeclineReason.class)
    void createsDeclinedTransactionWithReason(DeclineReason reason) {
        assertThat(transaction(TransactionType.SPEND, "10.00", DECLINED, reason).declineReason())
                .isEqualTo(reason);
    }

    @Test
    void rejectsDeclinedTransactionWithoutReason() {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> transaction(TransactionType.SPEND, "10.00", DECLINED, null))
                .withMessageContaining("declineReason");
    }

    @ParameterizedTest
    @EnumSource(value = TransactionStatus.class, names = "DECLINED", mode = EnumSource.Mode.EXCLUDE)
    void rejectsReasonWhenNotDeclined(TransactionStatus status) {
        assertThatIllegalArgumentException()
                .isThrownBy(() ->
                        transaction(TransactionType.SPEND, "10.00", status, DeclineReason.INSUFFICIENT_FUNDS))
                .withMessageContaining("declineReason");
    }

    @ParameterizedTest
    @ValueSource(strings = {"0.00", "-0.01", "1.001"})
    void rejectsInvalidAmount(String amount) {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> transaction(TransactionType.SPEND, amount, SUCCESSFUL, null));
    }

    private static Transaction transaction(
            TransactionType type, String amount, TransactionStatus status, DeclineReason reason) {
        return new Transaction(
                UUID.randomUUID(), UUID.randomUUID(), type, eur(amount), status, reason, Instant.EPOCH);
    }
}
