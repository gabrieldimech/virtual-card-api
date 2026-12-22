package com.virtualcard.transaction.application;

import static com.virtualcard.common.domain.MoneyFixtures.eur;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import com.virtualcard.PostgresTestConfiguration;
import com.virtualcard.card.application.CardService;
import com.virtualcard.card.application.CreateCardCommand;
import com.virtualcard.card.domain.Card;
import com.virtualcard.card.domain.CardNotFoundException;
import com.virtualcard.card.domain.CardType;
import com.virtualcard.transaction.application.port.out.TransactionStore;
import com.virtualcard.transaction.domain.Transaction;
import com.virtualcard.transaction.domain.TransactionStatus;
import com.virtualcard.transaction.domain.TransactionType;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

@SpringBootTest
@Import(PostgresTestConfiguration.class)
class TransactionHistoryServiceIT {

    @Autowired
    private TransactionHistoryService history;

    @Autowired
    private CardService cardService;

    @Autowired
    private TransactionStore transactions;

    @Test
    void listsTransactionsInPagesNewestFirst() {
        Card card = cardService.createCard(
                new CreateCardCommand("Cardholder " + UUID.randomUUID(), CardType.STANDARD, eur("100.00")),
                UUID.randomUUID().toString());
        Transaction topUp = new Transaction(
                UUID.randomUUID(),
                card.id(),
                TransactionType.TOP_UP,
                eur("1"),
                TransactionStatus.SUCCESSFUL,
                null,
                card.createdAt().plusSeconds(1));
        transactions.insert(topUp);

        assertThat(history.list(card.id(), 0, 1)).containsExactly(topUp);
        assertThat(history.list(card.id(), 1, 1))
                .extracting(Transaction::type)
                .containsExactly(TransactionType.INITIAL_LOAD);
        assertThat(history.list(card.id(), 2, 1)).isEmpty();
    }

    @Test
    void unknownCardIsNotFound() {
        UUID id = UUID.randomUUID();

        assertThatExceptionOfType(CardNotFoundException.class).isThrownBy(() -> history.list(id, 0, 10));
    }
}
