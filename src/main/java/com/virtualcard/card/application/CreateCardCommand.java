package com.virtualcard.card.application;

import com.virtualcard.card.domain.CardType;
import com.virtualcard.common.domain.Money;
import java.util.Objects;

public record CreateCardCommand(String cardholderName, CardType type, Money initialBalance) {

    public CreateCardCommand {
        Objects.requireNonNull(cardholderName, "cardholderName must not be null");
        // Money normalises the scale, so 10 and 10.00 give the same request hash
        Objects.requireNonNull(type, "type must not be null");
        Objects.requireNonNull(initialBalance, "initialBalance must not be null");
        if (type.requiresInitialBalance() && !initialBalance.isPositive()) {
            throw new IllegalArgumentException("a " + type + " card needs an initial balance");
        }
    }
}
