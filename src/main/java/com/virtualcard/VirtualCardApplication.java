package com.virtualcard;

import com.virtualcard.card.service.CardExpiryProperties;
import com.virtualcard.common.api.AmountLimits;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

@SpringBootApplication
@EnableConfigurationProperties({AmountLimits.class, CardExpiryProperties.class})
public class VirtualCardApplication {

    public static void main(String[] args) {
        SpringApplication.run(VirtualCardApplication.class, args);
    }
}
