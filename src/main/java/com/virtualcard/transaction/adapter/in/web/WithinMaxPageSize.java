package com.virtualcard.transaction.adapter.in.web;

import jakarta.validation.Constraint;
import jakarta.validation.Payload;
import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** The page size must not exceed {@link HistoryProperties#maxPageSize()}. */
@Documented
@Constraint(validatedBy = WithinMaxPageSizeValidator.class)
@Target({ElementType.PARAMETER, ElementType.FIELD})
@Retention(RetentionPolicy.RUNTIME)
@interface WithinMaxPageSize {

    String message() default "must not exceed the maximum page size";

    Class<?>[] groups() default {};

    Class<? extends Payload>[] payload() default {};
}
