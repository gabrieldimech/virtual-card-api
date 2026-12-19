package com.virtualcard.card.service;

import com.virtualcard.common.domain.MoneyUtil;
import java.math.BigDecimal;
import java.util.Objects;

public record CreateCardCommand(String cardholderName, BigDecimal initialBalance) {

    public CreateCardCommand {
        Objects.requireNonNull(cardholderName, "cardholderName must not be null");
        // 10 and 10.00 are the same request, so they must produce the same request hash
        initialBalance = MoneyUtil.normalise(initialBalance);
    }
}
