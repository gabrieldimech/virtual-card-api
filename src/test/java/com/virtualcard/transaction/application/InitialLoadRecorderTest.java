package com.virtualcard.transaction.application;

import static com.virtualcard.common.domain.MoneyFixtures.eur;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.virtualcard.card.domain.Card;
import com.virtualcard.card.domain.CardStatus;
import com.virtualcard.card.domain.CardType;
import com.virtualcard.common.domain.Money;
import com.virtualcard.transaction.application.port.out.TransactionStore;
import com.virtualcard.transaction.domain.Transaction;
import com.virtualcard.transaction.domain.TransactionStatus;
import com.virtualcard.transaction.domain.TransactionType;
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
    private TransactionStore transactions;

    @Test
    void recordsTheInitialBalanceAsASuccessfulLoad() {
        UUID cardId = UUID.randomUUID();

        new InitialLoadRecorder(transactions).recordInitialLoad(card(cardId, eur("100.00")));

        ArgumentCaptor<Transaction> load = ArgumentCaptor.forClass(Transaction.class);
        verify(transactions).insert(load.capture());
        assertThat(load.getValue())
                .isEqualTo(new Transaction(
                        load.getValue().id(),
                        cardId,
                        TransactionType.INITIAL_LOAD,
                        eur("100.00"),
                        TransactionStatus.SUCCESSFUL,
                        null,
                        CREATED));
    }

    @Test
    void writesNoLedgerRowForAZeroBalance() {
        new InitialLoadRecorder(transactions).recordInitialLoad(card(UUID.randomUUID(), eur("0")));

        verifyNoInteractions(transactions);
    }

    private static Card card(UUID id, Money balance) {
        return new Card(id, "Test Cardholder", CardType.STANDARD, balance, CardStatus.ACTIVE, CREATED, CREATED,
                CREATED.plusSeconds(3600));
    }
}
