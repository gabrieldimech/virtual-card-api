package com.virtualcard.card.service;

import com.virtualcard.common.domain.Money;
import java.util.Objects;

public record CreateCardCommand(String cardholderName, Money initialBalance) {

    public CreateCardCommand {
        Objects.requireNonNull(cardholderName, "cardholderName must not be null");
        // Money normalises the scale, so 10 and 10.00 give the same request hash
        Objects.requireNonNull(initialBalance, "initialBalance must not be null");
    }
}
