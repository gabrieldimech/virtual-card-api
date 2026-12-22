package com.virtualcard.common.adapter.in.web;

import jakarta.validation.Constraint;
import jakarta.validation.Payload;
import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** The amount must not exceed the maximum configured in {@link AmountLimits}. Null is valid. */
@Documented
@Constraint(validatedBy = WithinLimitValidator.class)
@Target({ElementType.FIELD, ElementType.PARAMETER, ElementType.RECORD_COMPONENT})
@Retention(RetentionPolicy.RUNTIME)
public @interface WithinLimit {

    LimitedAmount value();

    String message() default "must not exceed the maximum";

    Class<?>[] groups() default {};

    Class<? extends Payload>[] payload() default {};
}
