package com.virtualcard.card.persistence;

import static com.virtualcard.jooq.Tables.CARD;

import com.virtualcard.card.domain.Card;
import com.virtualcard.card.domain.CardStatus;
import com.virtualcard.common.domain.CurrencyCode;
import com.virtualcard.common.domain.Money;
import com.virtualcard.jooq.tables.records.CardRecord;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.jooq.Condition;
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
                .set(CARD.BALANCE, card.balance().amount())
                .set(CARD.CURRENCY, card.currency().name())
                .set(CARD.STATUS, card.status().name())
                .set(CARD.CREATED_AT, card.createdAt().atOffset(ZoneOffset.UTC))
                .set(CARD.UPDATED_AT, card.updatedAt().atOffset(ZoneOffset.UTC))
                .set(CARD.EXPIRES_AT, card.expiresAt().atOffset(ZoneOffset.UTC))
                .execute();
    }

    public Optional<Card> findById(UUID id) {
        return dsl.selectFrom(CARD).where(CARD.ID.eq(id)).fetchOptional(CardRepository::toCard);
    }

    /**
     * Takes the amount from the card if it is ACTIVE, not expired, in the same currency and has enough funds. The
     * check and the change are one statement, so concurrent debits cannot overdraw the card.
     *
     * @return the new balance, or empty if the card is missing, not ACTIVE, expired, in another currency or short of
     *     funds
     */
    public Optional<Money> debitIfAllowed(UUID id, Money amount, Instant now) {
        BigDecimal debit = amount.requirePositive().amount();
        return dsl.update(CARD)
                .set(CARD.BALANCE, CARD.BALANCE.minus(debit))
                .set(CARD.UPDATED_AT, DSL.currentOffsetDateTime())
                .where(CARD.ID.eq(id))
                .and(isUsable(now))
                .and(CARD.CURRENCY.eq(amount.currency().name()))
                .and(CARD.BALANCE.ge(debit))
                .returning(CARD.BALANCE, CARD.CURRENCY)
                .fetchOptional()
                .map(CardRepository::balanceOf);
    }

    /**
     * Adds the amount to the card if it is ACTIVE, not expired and in the same currency.
     *
     * @return the new balance, or empty if the card is missing, not ACTIVE, expired or in another currency
     */
    public Optional<Money> creditIfAllowed(UUID id, Money amount, Instant now) {
        BigDecimal credit = amount.requirePositive().amount();
        return dsl.update(CARD)
                .set(CARD.BALANCE, CARD.BALANCE.plus(credit))
                .set(CARD.UPDATED_AT, DSL.currentOffsetDateTime())
                .where(CARD.ID.eq(id))
                .and(isUsable(now))
                .and(CARD.CURRENCY.eq(amount.currency().name()))
                .returning(CARD.BALANCE, CARD.CURRENCY)
                .fetchOptional()
                .map(CardRepository::balanceOf);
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

    /**
     * Closes up to {@code limit} expired cards that are not CLOSED yet. Skips cards that are locked, for example by
     * a payment, rather than waiting for them. Call it in a transaction, which holds the locks.
     *
     * @return how many cards were closed
     */
    public int closeExpired(Instant now, int limit) {
        List<UUID> expired = dsl.select(CARD.ID)
                .from(CARD)
                // Inlined, so PostgreSQL can tell that the partial index applies
                .where(CARD.STATUS.ne(DSL.inline(CardStatus.CLOSED.name())))
                .and(CARD.EXPIRES_AT.le(now.atOffset(ZoneOffset.UTC)))
                .orderBy(CARD.EXPIRES_AT)
                .limit(limit)
                .forUpdate()
                .skipLocked()
                .fetch(CARD.ID);
        return dsl.update(CARD)
                .set(CARD.STATUS, CardStatus.CLOSED.name())
                .set(CARD.UPDATED_AT, DSL.currentOffsetDateTime())
                .where(CARD.ID.in(expired))
                .execute();
    }

    private static Condition isUsable(Instant now) {
        return CARD.STATUS.eq(CardStatus.ACTIVE.name()).and(CARD.EXPIRES_AT.gt(now.atOffset(ZoneOffset.UTC)));
    }

    private static Money balanceOf(CardRecord row) {
        return new Money(row.getBalance(), CurrencyCode.valueOf(row.getCurrency()));
    }

    private static Card toCard(CardRecord row) {
        return new Card(
                row.getId(),
                row.getCardholderName(),
                balanceOf(row),
                CardStatus.valueOf(row.getStatus()),
                row.getCreatedAt().toInstant(),
                row.getUpdatedAt().toInstant(),
                row.getExpiresAt().toInstant());
    }
}
