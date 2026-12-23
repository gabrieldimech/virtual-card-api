package com.virtualcard.card.adapter.out.persistence;

import static com.virtualcard.jooq.Tables.CARD;

import com.virtualcard.card.application.port.out.CardStore;
import com.virtualcard.card.domain.Card;
import com.virtualcard.card.domain.CardStatus;
import com.virtualcard.card.domain.CardType;
import com.virtualcard.common.domain.CurrencyCode;
import com.virtualcard.common.domain.Money;
import com.virtualcard.jooq.tables.records.CardRecord;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.jooq.DSLContext;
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

    @Override
    public Optional<Card> findByIdForUpdate(UUID id) {
        return dsl.selectFrom(CARD).where(CARD.ID.eq(id)).forUpdate().fetchOptional(JooqCardStore::toCard);
    }

    @Override
    public void update(Card card) {
        dsl.update(CARD)
                .set(CARD.BALANCE, card.balance().amount())
                .set(CARD.STATUS, card.status().name())
                .set(CARD.UPDATED_AT, card.updatedAt().atOffset(ZoneOffset.UTC))
                .where(CARD.ID.eq(card.id()))
                .execute();
    }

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
