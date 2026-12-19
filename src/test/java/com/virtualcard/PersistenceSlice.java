package com.virtualcard;

import com.virtualcard.card.persistence.CardRepository;
import com.virtualcard.idempotency.persistence.IdempotencyRepository;
import com.virtualcard.transaction.persistence.TransactionRepository;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.jooq.test.autoconfigure.JooqTest;
import org.springframework.context.annotation.Import;

/**
 * jOOQ slice with the real migrations and all repositories. Every test rolls back, and all tests using this
 * annotation share one context and one PostgreSQL container.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@JooqTest
@ImportAutoConfiguration(FlywayAutoConfiguration.class)
@Import({
    PostgresTestConfiguration.class,
    CardRepository.class,
    TransactionRepository.class,
    IdempotencyRepository.class
})
public @interface PersistenceSlice {}
