package com.virtualcard.idempotency.service;

import com.virtualcard.common.domain.CurrencyCode;
import com.virtualcard.common.domain.Money;
import java.math.BigDecimal;
import org.springframework.stereotype.Component;
import tools.jackson.core.JsonGenerator;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.SerializationContext;
import tools.jackson.databind.ValueDeserializer;
import tools.jackson.databind.ValueSerializer;
import tools.jackson.databind.module.SimpleModule;

/**
 * Writes and reads {@link Money} in stored responses, as {@code {"amount":10.00,"currency":"EUR"}}. A response stored before
 * cards had a currency has a bare number instead, which was always in euros. Without this, replaying such a
 * request would fail.
 */
@Component
class StoredMoneyModule extends SimpleModule {

    StoredMoneyModule() {
        super("StoredMoneyModule");
        addSerializer(Money.class, new MoneySerializer());
        addDeserializer(Money.class, new MoneyDeserializer());
    }

    /** Writes only the amount and the currency, not derived values such as {@code isPositive()}. */
    private static final class MoneySerializer extends ValueSerializer<Money> {

        @Override
        public void serialize(Money money, JsonGenerator generator, SerializationContext context) {
            generator.writeStartObject();
            generator.writeNumberProperty("amount", money.amount());
            generator.writeStringProperty("currency", money.currency().name());
            generator.writeEndObject();
        }
    }

    private static final class MoneyDeserializer extends ValueDeserializer<Money> {

        @Override
        public Money deserialize(JsonParser parser, DeserializationContext context) {
            if (parser.currentToken().isNumeric()) {
                return new Money(parser.getDecimalValue(), CurrencyCode.EUR);
            }
            if (parser.currentToken() != JsonToken.START_OBJECT) {
                return (Money) context.handleUnexpectedToken(Money.class, parser);
            }
            BigDecimal amount = null;
            CurrencyCode currency = null;
            for (String name = parser.nextName(); name != null; name = parser.nextName()) {
                parser.nextToken();
                switch (name) {
                    case "amount" -> amount = parser.getDecimalValue();
                    case "currency" -> currency = CurrencyCode.valueOf(parser.getString());
                    default -> parser.skipChildren();
                }
            }
            return new Money(amount, currency);
        }
    }
}
