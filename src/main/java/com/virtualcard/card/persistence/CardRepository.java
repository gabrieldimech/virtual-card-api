package com.virtualcard.card.persistence;

import static com.virtualcard.jooq.Tables.CARD;

import com.virtualcard.card.domain.Card;
import com.virtualcard.card.domain.CardStatus;
import com.virtualcard.common.domain.MoneyUtil;
import com.virtualcard.jooq.tables.records.CardRecord;
import java.math.BigDecimal;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.jooq.DSLContext;
import org.jooq.impl.DSL;
import org.springframework.stereotype.Repository;

@Repository
public class CardRepository {

    private final DSLContext dsl;

    public CardRepository(DSLContext dsl) {
        this.dsl = dsl;
    }

    public void insert(Card card) {
        dsl.insertInto(CARD)
                .set(CARD.ID, card.id())
                .set(CARD.CARDHOLDER_NAME, card.cardholderName())
                .set(CARD.BALANCE, card.balance())
                .set(CARD.STATUS, card.status().name())
                .set(CARD.CREATED_AT, card.createdAt().atOffset(ZoneOffset.UTC))
                .set(CARD.UPDATED_AT, card.updatedAt().atOffset(ZoneOffset.UTC))
                .execute();
    }

    public Optional<Card> findById(UUID id) {
        return dsl.selectFrom(CARD).where(CARD.ID.eq(id)).fetchOptional(CardRepository::toCard);
    }

    /**
     * Takes the amount from the card if it is ACTIVE and has enough funds. The check and the change are one
     * statement, so concurrent debits cannot overdraw the card.
     *
     * @return the new balance, or empty if the card is missing, not ACTIVE or short of funds
     */
    public Optional<BigDecimal> debitIfAllowed(UUID id, BigDecimal amount) {
        BigDecimal debit = MoneyUtil.requirePositive(amount);
        return dsl.update(CARD)
                .set(CARD.BALANCE, CARD.BALANCE.minus(debit))
                .set(CARD.UPDATED_AT, DSL.currentOffsetDateTime())
                .where(CARD.ID.eq(id))
                .and(CARD.STATUS.eq(CardStatus.ACTIVE.name()))
                .and(CARD.BALANCE.ge(debit))
                .returning(CARD.BALANCE)
                .fetchOptional()
                .map(CardRecord::getBalance);
    }

    /**
     * Adds the amount to the card if it is ACTIVE.
     *
     * @return the new balance, or empty if the card is missing or not ACTIVE
     */
    public Optional<BigDecimal> creditIfActive(UUID id, BigDecimal amount) {
        BigDecimal credit = MoneyUtil.requirePositive(amount);
        return dsl.update(CARD)
                .set(CARD.BALANCE, CARD.BALANCE.plus(credit))
                .set(CARD.UPDATED_AT, DSL.currentOffsetDateTime())
                .where(CARD.ID.eq(id))
                .and(CARD.STATUS.eq(CardStatus.ACTIVE.name()))
                .returning(CARD.BALANCE)
                .fetchOptional()
                .map(CardRecord::getBalance);
    }

    /**
     * Moves the card to the target status if its current status allows it. The check and the change are one
     * statement, so a concurrent change cannot reopen a closed card. A card already in the target status is
     * returned unchanged.
     *
     * @return the card as it is now, or empty if it is missing or the transition is not allowed
     */
    public Optional<Card> changeStatusIfAllowed(UUID id, CardStatus target) {
        List<String> allowedFrom = Arrays.stream(CardStatus.values())
                .filter(status -> status == target || status.canTransitionTo(target))
                .map(CardStatus::name)
                .toList();
        return dsl.update(CARD)
                .set(CARD.STATUS, target.name())
                .set(
                        CARD.UPDATED_AT,
                        DSL.when(CARD.STATUS.eq(target.name()), CARD.UPDATED_AT)
                                .otherwise(DSL.currentOffsetDateTime()))
                .where(CARD.ID.eq(id))
                .and(CARD.STATUS.in(allowedFrom))
                .returning()
                .fetchOptional()
                .map(CardRepository::toCard);
    }

    private static Card toCard(CardRecord row) {
        return new Card(
                row.getId(),
                row.getCardholderName(),
                row.getBalance(),
                CardStatus.valueOf(row.getStatus()),
                row.getCreatedAt().toInstant(),
                row.getUpdatedAt().toInstant());
    }
}
