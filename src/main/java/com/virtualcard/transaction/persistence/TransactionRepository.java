package com.virtualcard.transaction.persistence;

import static com.virtualcard.jooq.Tables.CARD_TRANSACTION;

import com.virtualcard.common.domain.MoneyUtil;
import com.virtualcard.jooq.tables.records.CardTransactionRecord;
import com.virtualcard.transaction.domain.DeclineReason;
import com.virtualcard.transaction.domain.Transaction;
import com.virtualcard.transaction.domain.TransactionStatus;
import com.virtualcard.transaction.domain.TransactionType;
import java.math.BigDecimal;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.jooq.DSLContext;
import org.jooq.impl.DSL;
import org.springframework.stereotype.Repository;

/** The ledger is append-only, so there are deliberately no update or delete methods. */
@Repository
public class TransactionRepository {

    private final DSLContext dsl;

    public TransactionRepository(DSLContext dsl) {
        this.dsl = dsl;
    }

    public void insert(Transaction transaction) {
        DeclineReason declineReason = transaction.declineReason();
        dsl.insertInto(CARD_TRANSACTION)
                .set(CARD_TRANSACTION.ID, transaction.id())
                .set(CARD_TRANSACTION.CARD_ID, transaction.cardId())
                .set(CARD_TRANSACTION.TYPE, transaction.type().name())
                .set(CARD_TRANSACTION.AMOUNT, transaction.amount())
                .set(CARD_TRANSACTION.STATUS, transaction.status().name())
                .set(CARD_TRANSACTION.DECLINE_REASON, declineReason == null ? null : declineReason.name())
                .set(CARD_TRANSACTION.CREATED_AT, transaction.createdAt().atOffset(ZoneOffset.UTC))
                .execute();
    }

    /**
     * Returns one page of a card's transactions, newest first. The id breaks ties between equal timestamps, so
     * the order is stable across pages.
     *
     * @param page zero-based page number
     */
    public List<Transaction> findByCardId(UUID cardId, int page, int size) {
        if (page < 0 || size < 1) {
            throw new IllegalArgumentException("page must not be negative and size must be at least 1");
        }
        return dsl.selectFrom(CARD_TRANSACTION)
                .where(CARD_TRANSACTION.CARD_ID.eq(cardId))
                .orderBy(CARD_TRANSACTION.CREATED_AT.desc(), CARD_TRANSACTION.ID.desc())
                .limit(size)
                .offset((long) page * size)
                .fetch(TransactionRepository::toTransaction);
    }

    /**
     * Returns the balance the ledger implies: SUCCESSFUL loads and top-ups minus SUCCESSFUL spends, or zero if
     * there are none.
     */
    public BigDecimal sumSuccessfulByCard(UUID cardId) {
        BigDecimal sum = dsl.select(DSL.sum(DSL.when(
                                CARD_TRANSACTION.TYPE.eq(TransactionType.SPEND.name()), CARD_TRANSACTION.AMOUNT.neg())
                        .otherwise(CARD_TRANSACTION.AMOUNT)))
                .from(CARD_TRANSACTION)
                .where(CARD_TRANSACTION.CARD_ID.eq(cardId))
                .and(CARD_TRANSACTION.STATUS.eq(TransactionStatus.SUCCESSFUL.name()))
                .fetchSingle()
                .value1();
        return MoneyUtil.normalise(sum == null ? BigDecimal.ZERO : sum);
    }

    private static Transaction toTransaction(CardTransactionRecord row) {
        String declineReason = row.getDeclineReason();
        return new Transaction(
                row.getId(),
                row.getCardId(),
                TransactionType.valueOf(row.getType()),
                row.getAmount(),
                TransactionStatus.valueOf(row.getStatus()),
                declineReason == null ? null : DeclineReason.valueOf(declineReason),
                row.getCreatedAt().toInstant());
    }
}
