package com.virtualcard.transaction.adapter.in.web;

import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;

class WithinMaxPageSizeValidator implements ConstraintValidator<WithinMaxPageSize, Integer> {

    private final int maximum;

    WithinMaxPageSizeValidator(HistoryProperties properties) {
        this.maximum = properties.maxPageSize();
    }

    @Override
    public boolean isValid(Integer value, ConstraintValidatorContext context) {
        if (value == null || value <= maximum) {
            return true;
        }
        context.disableDefaultConstraintViolation();
        context.buildConstraintViolationWithTemplate("must be at most " + maximum).addConstraintViolation();
        return false;
    }
}
