package com.virtualcard.transaction.application;

import static com.virtualcard.common.domain.MoneyFixtures.eur;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.virtualcard.card.application.port.out.CardStore;
import com.virtualcard.card.domain.Card;
import com.virtualcard.card.domain.CardNotFoundException;
import com.virtualcard.card.domain.CardStatus;
import com.virtualcard.card.domain.CardType;
import com.virtualcard.transaction.application.port.out.TransactionStore;
import com.virtualcard.transaction.domain.Transaction;
import com.virtualcard.transaction.domain.TransactionStatus;
import com.virtualcard.transaction.domain.TransactionType;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class TransactionHistoryServiceTest {

    private static final Instant NOW = Instant.parse("2026-01-01T10:00:00Z");

    @Mock
    private CardStore cards;

    @Mock
    private TransactionStore transactions;

    private TransactionHistoryService service;

    @BeforeEach
    void setUp() {
        service = new TransactionHistoryService(cards, transactions);
    }

    @Test
    void returnsTheRequestedPage() {
        Card card = new Card(
                UUID.randomUUID(), "Test Cardholder", CardType.STANDARD, eur("10"), CardStatus.ACTIVE, NOW, NOW, NOW.plusSeconds(60));
        Transaction transaction = new Transaction(
                UUID.randomUUID(),
                card.id(),
                TransactionType.TOP_UP,
                eur("1"),
                TransactionStatus.SUCCESSFUL,
                null,
                NOW);
        when(cards.findById(card.id())).thenReturn(Optional.of(card));
        when(transactions.findByCardId(card.id(), 2, 25)).thenReturn(List.of(transaction));

        assertThat(service.list(card.id(), 2, 25)).containsExactly(transaction);
    }

    @Test
    void throwsWhenTheCardDoesNotExist() {
        UUID id = UUID.randomUUID();
        when(cards.findById(id)).thenReturn(Optional.empty());

        assertThatExceptionOfType(CardNotFoundException.class).isThrownBy(() -> service.list(id, 0, 10));

        verifyNoInteractions(transactions);
    }
}
