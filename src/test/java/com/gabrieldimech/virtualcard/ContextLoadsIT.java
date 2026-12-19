package com.gabrieldimech.virtualcard;

import static org.assertj.core.api.Assertions.assertThat;

import org.jooq.DSLContext;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

@SpringBootTest
@Import(PostgresTestConfiguration.class)
class ContextLoadsIT {

    @Autowired
    private DSLContext dsl;

    @Test
    void contextLoads() {
        assertThat(dsl.selectOne().fetchOne(0, Integer.class)).isEqualTo(1);
    }
}
