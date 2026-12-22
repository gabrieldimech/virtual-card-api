package com.virtualcard.card.adapter.out.persistence;

import static com.virtualcard.jooq.Tables.CARD;

import com.virtualcard.card.application.port.out.CardStore;
import com.virtualcard.card.domain.Card;
import com.virtualcard.card.domain.CardStatus;
import com.virtualcard.card.domain.CardType;
import com.virtualcard.common.domain.CurrencyCode;
import com.virtualcard.common.domain.Money;
import com.virtualcard.jooq.tables.records.CardRecord;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import org.jooq.Condition;
import org.jooq.DSLContext;
import org.jooq.Field;
import org.jooq.impl.DSL;
import org.springframework.stereotype.Repository;

@Repository
public class JooqCardStore implements CardStore {

    private final DSLContext dsl;

    public JooqCardStore(DSLContext dsl) {
        this.dsl = dsl;
    }

    @Override
    public void insert(Card card) {
        dsl.insertInto(CARD)
                .set(CARD.ID, card.id())
                .set(CARD.CARDHOLDER_NAME, card.cardholderName())
                .set(CARD.TYPE, card.type().name())
                .set(CARD.BALANCE, card.balance().amount())
                .set(CARD.CURRENCY, card.currency().name())
                .set(CARD.STATUS, card.status().name())
                .set(CARD.CREATED_AT, card.createdAt().atOffset(ZoneOffset.UTC))
                .set(CARD.UPDATED_AT, card.updatedAt().atOffset(ZoneOffset.UTC))
                .set(CARD.EXPIRES_AT, card.expiresAt().atOffset(ZoneOffset.UTC))
                .execute();
    }

    @Override
    public Optional<Card> findById(UUID id) {
        return dsl.selectFrom(CARD).where(CARD.ID.eq(id)).fetchOptional(JooqCardStore::toCard);
    }

    /**
     * Takes the amount from the card if it is ACTIVE, not expired, in the same currency and has enough funds. The
     * check and the change are one statement, so concurrent debits cannot overdraw the card. The card type's rules
     * are part of the same statement: it only matches types whose rules allow this spend, and sets the status they
     * give after a spend, so a single-use card is closed by its spend and a second concurrent spend finds it CLOSED.
     *
     * @return the new balance, or empty if the card is missing, not ACTIVE, expired, in another currency, refused by
     *     its type or short of funds
     */
    @Override
    public Optional<Money> debitIfAllowed(UUID id, Money amount, Instant now) {
        BigDecimal debit = amount.requirePositive().amount();
        return dsl.update(CARD)
                .set(CARD.BALANCE, CARD.BALANCE.minus(debit))
                .set(CARD.STATUS, statusAfterSpend())
                .set(CARD.UPDATED_AT, DSL.currentOffsetDateTime())
                .where(CARD.ID.eq(id))
                .and(isUsable(now))
                .and(CARD.CURRENCY.eq(amount.currency().name()))
                .and(CARD.TYPE.notIn(typesWhere(type -> type.declinesSpend(amount).isPresent())))
                .and(CARD.BALANCE.ge(debit))
                .returning(CARD.BALANCE, CARD.CURRENCY)
                .fetchOptional()
                .map(JooqCardStore::balanceOf);
    }

    /**
     * Adds the amount to the card if it is ACTIVE, not expired, in the same currency and of a type whose rules
     * allow this top-up.
     *
     * @return the new balance, or empty if the card is missing, not ACTIVE, expired, in another currency or refused
     *     by its type
     */
    @Override
    public Optional<Money> creditIfAllowed(UUID id, Money amount, Instant now) {
        BigDecimal credit = amount.requirePositive().amount();
        return dsl.update(CARD)
                .set(CARD.BALANCE, CARD.BALANCE.plus(credit))
                .set(CARD.UPDATED_AT, DSL.currentOffsetDateTime())
                .where(CARD.ID.eq(id))
                .and(isUsable(now))
                .and(CARD.CURRENCY.eq(amount.currency().name()))
                .and(CARD.TYPE.notIn(typesWhere(type -> type.declinesTopUp(amount).isPresent())))
                .returning(CARD.BALANCE, CARD.CURRENCY)
                .fetchOptional()
                .map(JooqCardStore::balanceOf);
    }

    /**
     * The names of the card types for which the predicate holds. The rules are evaluated here, in Java, for every
     * type, and the UPDATE filters on the type column, so the SQL always follows {@link CardType}.
     */
    private static List<String> typesWhere(Predicate<CardType> property) {
        return Arrays.stream(CardType.values())
                .filter(property)
                .map(CardType::name)
                .toList();
    }

    /**
     * The status an ACTIVE card has after an approved spend, by type: {@code CASE WHEN type IN (...) THEN 'CLOSED'
     * ... ELSE status END}. Types whose rules keep the card ACTIVE leave the status as it is.
     */
    private static Field<String> statusAfterSpend() {
        Map<CardStatus, List<String>> typesByStatus = Arrays.stream(CardType.values())
                .filter(type -> type.statusAfterSpend(CardStatus.ACTIVE) != CardStatus.ACTIVE)
                .collect(Collectors.groupingBy(
                        type -> type.statusAfterSpend(CardStatus.ACTIVE),
                        () -> new EnumMap<>(CardStatus.class),
                        Collectors.mapping(CardType::name, Collectors.toList())));
        Field<String> status = CARD.STATUS;
        for (Map.Entry<CardStatus, List<String>> entry : typesByStatus.entrySet()) {
            status = DSL.when(CARD.TYPE.in(entry.getValue()), entry.getKey().name()).otherwise(status);
        }
        return status;
    }

    /**
     * Moves the card to the target status if its current status allows it. The check and the change are one
     * statement, so a concurrent change cannot reopen a closed card. A card already in the target status is
     * returned unchanged.
     *
     * @return the card as it is now, or empty if it is missing or the transition is not allowed
     */
    @Override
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
                .map(JooqCardStore::toCard);
    }

    /**
     * Closes up to {@code limit} expired cards that are not CLOSED yet. Skips cards that are locked, for example by
     * a payment, rather than waiting for them. Call it in a transaction, which holds the locks.
     *
     * @return how many cards were closed
     */
    @Override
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
                CardType.valueOf(row.getType()),
                balanceOf(row),
                CardStatus.valueOf(row.getStatus()),
                row.getCreatedAt().toInstant(),
                row.getUpdatedAt().toInstant(),
                row.getExpiresAt().toInstant());
    }
}
