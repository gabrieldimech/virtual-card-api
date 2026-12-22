package com.virtualcard;

import com.virtualcard.card.adapter.out.persistence.JooqCardStore;
import com.virtualcard.idempotency.adapter.out.persistence.JooqIdempotencyStore;
import com.virtualcard.transaction.adapter.out.persistence.JooqTransactionStore;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.jooq.test.autoconfigure.JooqTest;
import org.springframework.context.annotation.Import;

/**
 * jOOQ slice with the real migrations and the persistence adapters. Every test rolls back, and all tests using this
 * annotation share one context and one PostgreSQL container.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@JooqTest
@ImportAutoConfiguration(FlywayAutoConfiguration.class)
@Import({
    PostgresTestConfiguration.class,
    JooqCardStore.class,
    JooqTransactionStore.class,
    JooqIdempotencyStore.class
})
public @interface PersistenceSlice {}
