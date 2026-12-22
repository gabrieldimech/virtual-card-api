package com.virtualcard.common.adapter.in.web;

import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;
import java.math.BigDecimal;

class WithinLimitValidator implements ConstraintValidator<WithinLimit, BigDecimal> {

    private final AmountLimits limits;

    private BigDecimal maximum;

    WithinLimitValidator(AmountLimits limits) {
        this.limits = limits;
    }

    @Override
    public void initialize(WithinLimit constraint) {
        maximum = limits.maximumFor(constraint.value());
    }

    @Override
    public boolean isValid(BigDecimal value, ConstraintValidatorContext context) {
        if (value == null || value.compareTo(maximum) <= 0) {
            return true;
        }
        context.disableDefaultConstraintViolation();
        context.buildConstraintViolationWithTemplate("must be at most " + maximum.toPlainString())
                .addConstraintViolation();
        return false;
    }
}
