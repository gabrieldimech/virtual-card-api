package com.virtualcard;

import static org.assertj.core.api.Assertions.assertThat;

import com.zaxxer.hikari.HikariDataSource;
import org.jooq.DSLContext;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;

@SpringBootTest
@Import(PostgresTestConfiguration.class)
class ContextLoadsIT {

    @Autowired
    private DSLContext dsl;

    @Autowired
    private HikariDataSource dataSource;

    @Autowired
    private AbstractPlatformTransactionManager transactionManager;

    @Test
    void contextLoads() {
        assertThat(dsl.selectOne().fetchOne(0, Integer.class)).isEqualTo(1);
    }

    @Test
    void databaseLimitsAreApplied() {
        assertThat(dataSource.getMaximumPoolSize()).isEqualTo(10);
        assertThat(dataSource.getConnectionTimeout()).isEqualTo(3000);
        assertThat(transactionManager.getDefaultTimeout()).isEqualTo(30);
    }
}
