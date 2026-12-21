package com.virtualcard.transaction.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.virtualcard.card.domain.CardCreatedEvent;
import com.virtualcard.transaction.domain.Transaction;
import com.virtualcard.transaction.domain.TransactionStatus;
import com.virtualcard.transaction.domain.TransactionType;
import com.virtualcard.transaction.persistence.TransactionRepository;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class InitialLoadRecorderTest {

    private static final Instant CREATED = Instant.parse("2026-01-01T10:00:00Z");

    @Mock
    private TransactionRepository transactions;

    @Test
    void recordsTheInitialBalanceAsASuccessfulLoad() {
        UUID cardId = UUID.randomUUID();

        new InitialLoadRecorder(transactions).on(new CardCreatedEvent(cardId, new BigDecimal("100.00"), CREATED));

        ArgumentCaptor<Transaction> load = ArgumentCaptor.forClass(Transaction.class);
        verify(transactions).insert(load.capture());
        assertThat(load.getValue())
                .isEqualTo(new Transaction(
                        load.getValue().id(),
                        cardId,
                        TransactionType.INITIAL_LOAD,
                        new BigDecimal("100.00"),
                        TransactionStatus.SUCCESSFUL,
                        null,
                        CREATED));
    }

    @Test
    void writesNoLedgerRowForAZeroBalance() {
        new InitialLoadRecorder(transactions).on(new CardCreatedEvent(UUID.randomUUID(), BigDecimal.ZERO, CREATED));

        verifyNoInteractions(transactions);
    }
}
