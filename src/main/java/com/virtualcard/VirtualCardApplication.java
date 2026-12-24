package com.virtualcard;

import com.virtualcard.audit.application.AuditProperties;
import com.virtualcard.card.application.CardExpiryProperties;
import com.virtualcard.common.adapter.in.web.AmountLimits;
import com.virtualcard.common.adapter.in.web.RateLimitProperties;
import com.virtualcard.idempotency.application.IdempotencyProperties;
import com.virtualcard.transaction.adapter.in.web.HistoryProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

@SpringBootApplication
@EnableConfigurationProperties({
    AmountLimits.class,
    AuditProperties.class,
    CardExpiryProperties.class,
    HistoryProperties.class,
    IdempotencyProperties.class,
    RateLimitProperties.class
})
public class VirtualCardApplication {

    public static void main(String[] args) {
        SpringApplication.run(VirtualCardApplication.class, args);
    }
}
