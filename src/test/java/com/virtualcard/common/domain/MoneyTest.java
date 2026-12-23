package com.virtualcard.common.domain;

import static com.virtualcard.common.domain.MoneyFixtures.money;
import static com.virtualcard.common.domain.CurrencyCode.EUR;
import static com.virtualcard.common.domain.CurrencyCode.GBP;
import static com.virtualcard.common.domain.CurrencyCode.USD;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

import java.math.BigDecimal;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class MoneyTest {

    @ParameterizedTest
    @ValueSource(strings = {"10", "10.0", "10.00", "10.000"})
    void normalisesToTwoDecimalPlacesSoEqualAmountsAreEqual(String amount) {
        Money money = money(amount, EUR);

        assertThat(money).isEqualTo(money("10.00", EUR));
        assertThat(money.amount().scale()).isEqualTo(2);
    }

    @Test
    void sameAmountInAnotherCurrencyIsNotEqual() {
        assertThat(money("10.00", EUR)).isNotEqualTo(money("10.00", USD));
    }

    @ParameterizedTest
    @CsvSource({"10.5, 10.50", "10.5500, 10.55", "1E+3, 1000.00", "0, 0.00", "-1, -1.00"})
    void keepsTheValueWithTwoDecimalPlaces(String amount, String expected) {
        assertThat(money(amount, EUR).amount()).isEqualTo(new BigDecimal(expected));
    }

    @ParameterizedTest
    @ValueSource(strings = {"0.001", "10.005", "-0.001"})
    void rejectsMoreThanTwoDecimalPlacesInsteadOfRounding(String amount) {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> money(amount, EUR))
                .withMessageContaining("decimal places");
    }

    @Test
    void requirePositiveAcceptsTheSmallestAmount() {
        assertThat(money("0.01", EUR).requirePositive()).isEqualTo(money("0.01", EUR));
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "0.00", "-0.01", "-100"})
    void requirePositiveRejectsAmountsThatAreNotPositive(String amount) {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> money(amount, EUR).requirePositive())
                .withMessageContaining("greater than zero");
    }

    @Test
    void requiresAnAmountAndACurrency() {
        assertThatNullPointerException().isThrownBy(() -> new Money(null, EUR));
        assertThatNullPointerException().isThrownBy(() -> new Money(BigDecimal.ONE, null));
    }

    @Test
    void addsAndSubtractsInOneCurrency() {
        assertThat(money("10.50", GBP).plus(money("0.50", GBP))).isEqualTo(money("11.00", GBP));
        assertThat(money("10.50", GBP).minus(money("0.51", GBP))).isEqualTo(money("9.99", GBP));
        assertThat(money("1.00", GBP).isLessThan(money("1.01", GBP))).isTrue();
        assertThat(money("1.00", GBP).isLessThan(money("1", GBP))).isFalse();
    }

    @Test
    void refusesToMixCurrencies() {
        Money euros = money("10.00", EUR);
        Money dollars = money("1.00", USD);

        assertThatIllegalArgumentException()
                .isThrownBy(() -> euros.plus(dollars))
                .withMessage("cannot combine EUR with USD");
        assertThatIllegalArgumentException().isThrownBy(() -> euros.minus(dollars));
        assertThatIllegalArgumentException().isThrownBy(() -> euros.isLessThan(dollars));
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "0.00", "-0.01"})
    void requirePositiveRejectsZeroAndNegative(String amount) {
        assertThatIllegalArgumentException().isThrownBy(() -> money(amount, EUR).requirePositive());
    }

    @Test
    void signAndCurrencyChecks() {
        assertThat(money("0.01", EUR).isPositive()).isTrue();
        assertThat(money("0", EUR).isPositive()).isFalse();
        assertThat(money("-0.01", EUR).isNegative()).isTrue();
        assertThat(money("0", USD).isIn(USD)).isTrue();
        assertThat(money("0", USD).isIn(EUR)).isFalse();
    }

    @Test
    void printsAmountAndCurrency() {
        assertThat(money("1050", EUR)).hasToString("1050.00 EUR");
    }
}
