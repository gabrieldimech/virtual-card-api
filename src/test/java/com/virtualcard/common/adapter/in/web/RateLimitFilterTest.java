package com.virtualcard.common.adapter.in.web;

import static com.virtualcard.common.domain.MoneyFixtures.eur;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.matchesPattern;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.virtualcard.card.application.CardService;
import com.virtualcard.card.domain.Card;
import com.virtualcard.card.domain.CardStatus;
import com.virtualcard.card.domain.CardType;
import com.virtualcard.transaction.application.PaymentService;
import com.virtualcard.transaction.application.TransactionHistoryService;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** Buckets live as long as the context, so each test uses its own addresses and keys. Refills take minutes. */
@WebMvcTest
@TestPropertySource(
        properties = {
            "virtual-card.rate-limit.per-client.burst=3",
            "virtual-card.rate-limit.per-client.requests=1",
            "virtual-card.rate-limit.per-client.period=1m",
            "virtual-card.rate-limit.per-ip.burst=5",
            "virtual-card.rate-limit.per-ip.requests=1",
            "virtual-card.rate-limit.per-ip.period=1m",
            "virtual-card.max-request-size=1KB"
        })
class RateLimitFilterTest {

    private static final UUID CARD_ID = UUID.randomUUID();

    @Autowired
    private MockMvc mvc;

    @MockitoBean
    private CardService cardService;

    @MockitoBean
    private PaymentService paymentService;

    @MockitoBean
    private TransactionHistoryService historyService;

    @BeforeEach
    void cardExists() {
        Instant now = Instant.parse("2026-01-01T10:00:00Z");
        when(cardService.getCard(any()))
                .thenReturn(new Card(
                        CARD_ID, "Test Cardholder", CardType.STANDARD, eur("10"), CardStatus.ACTIVE, now, now, now.plusSeconds(1)));
    }

    @Test
    void burstBeyondTheLimitGets429() throws Exception {
        for (int i = 0; i < 3; i++) {
            getCard("198.51.100.1", null).andExpect(status().isOk());
        }

        String retryAfter = getCard("198.51.100.1", null)
                .andExpect(status().isTooManyRequests())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(header().string("X-Request-Id", matchesPattern(".+")))
                .andExpect(jsonPath("$.type").value("urn:virtual-card:problem:too-many-requests"))
                .andExpect(jsonPath("$.status").value(429))
                .andExpect(jsonPath("$.instance").value("/api/v1/cards/" + CARD_ID))
                .andReturn()
                .getResponse()
                .getHeader("Retry-After");

        assertThat(Integer.parseInt(retryAfter)).isBetween(50, 60);
        verify(cardService, times(3)).getCard(CARD_ID);
        getCard("198.51.100.2", null).andExpect(status().isOk());
    }

    @Test
    void eachApiKeyHasItsOwnLimit() throws Exception {
        for (int i = 0; i < 3; i++) {
            getCard("198.51.100.3", "client-a").andExpect(status().isOk());
        }
        // The key counts, not the address
        getCard("198.51.100.4", "client-a").andExpect(status().isTooManyRequests());

        getCard("198.51.100.4", "client-b").andExpect(status().isOk());
    }

    @Test
    void changingTheApiKeyDoesNotAvoidTheLimitOfTheAddress() throws Exception {
        for (int i = 0; i < 5; i++) {
            getCard("198.51.100.5", "new-key-" + i).andExpect(status().isOk());
        }

        getCard("198.51.100.5", "new-key-5").andExpect(status().isTooManyRequests());
    }

    @Test
    void unacceptableApiKeyCountsAsTheAddress() throws Exception {
        for (int i = 0; i < 3; i++) {
            getCard("198.51.100.6", "k".repeat(129) + i).andExpect(status().isOk());
        }

        getCard("198.51.100.6", null).andExpect(status().isTooManyRequests());
    }

    @Test
    void largeBodyGets413() throws Exception {
        mvc.perform(post("/api/v1/cards")
                        .header("Idempotency-Key", "key-1")
                        .header("X-Api-Key", "large-body")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(" ".repeat(1025)))
                .andExpect(status().isContentTooLarge())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value("urn:virtual-card:problem:request-too-large"));
    }

    private ResultActions getCard(String address, String apiKey) throws Exception {
        MockHttpServletRequestBuilder request = get("/api/v1/cards/" + CARD_ID).with(raw -> {
            raw.setRemoteAddr(address);
            return raw;
        });
        return mvc.perform(apiKey == null ? request : request.header("X-Api-Key", apiKey));
    }
}
