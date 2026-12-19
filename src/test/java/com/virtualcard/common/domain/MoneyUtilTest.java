package com.virtualcard.common.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

import java.math.BigDecimal;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class MoneyUtilTest {

    @ParameterizedTest
    @CsvSource({"10, 10.00", "10.5, 10.50", "10.55, 10.55", "10.5500, 10.55", "1E+3, 1000.00", "0, 0.00", "-1, -1.00"})
    void normalisesToTwoDecimalPlaces(BigDecimal value, String expected) {
        assertThat(MoneyUtil.normalise(value)).isEqualTo(new BigDecimal(expected));
    }

    @ParameterizedTest
    @ValueSource(strings = {"0.001", "10.005", "-0.001"})
    void rejectsMoreThanTwoDecimalPlacesInsteadOfRounding(BigDecimal value) {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> MoneyUtil.normalise(value))
                .withMessageContaining("decimal places");
    }

    @Test
    void acceptsTheSmallestPositiveAmount() {
        assertThat(MoneyUtil.requirePositive(new BigDecimal("0.01"))).isEqualTo(new BigDecimal("0.01"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "0.00", "-0.01", "-100"})
    void rejectsAmountsThatAreNotPositive(BigDecimal amount) {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> MoneyUtil.requirePositive(amount))
                .withMessageContaining("greater than zero");
    }

    @Test
    void rejectsNull() {
        assertThatNullPointerException().isThrownBy(() -> MoneyUtil.normalise(null));
        assertThatNullPointerException().isThrownBy(() -> MoneyUtil.requirePositive(null));
    }
}
