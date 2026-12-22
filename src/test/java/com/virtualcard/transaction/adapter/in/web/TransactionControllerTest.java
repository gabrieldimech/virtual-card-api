package com.virtualcard.transaction.adapter.in.web;

import static com.virtualcard.common.domain.MoneyFixtures.eur;
import static com.virtualcard.common.domain.MoneyFixtures.usd;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasItem;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.virtualcard.card.domain.CardNotFoundException;
import com.virtualcard.card.domain.DeclineReason;
import com.virtualcard.common.domain.Money;
import com.virtualcard.idempotency.domain.IdempotencyConflictException;
import com.virtualcard.transaction.application.PaymentResult;
import com.virtualcard.transaction.application.PaymentService;
import com.virtualcard.transaction.application.TransactionHistoryService;
import com.virtualcard.transaction.domain.Transaction;
import com.virtualcard.transaction.domain.TransactionStatus;
import com.virtualcard.transaction.domain.TransactionType;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

@WebMvcTest(TransactionController.class)
@TestPropertySource(
        properties = {
            "virtual-card.limits.max-spend=100.00",
            "virtual-card.limits.max-top-up=200.00",
            "virtual-card.history.default-page-size=15",
            "virtual-card.history.max-page-size=50"
        })
class TransactionControllerTest {

    private static final UUID CARD_ID = UUID.randomUUID();
    private static final Money AMOUNT = eur("10.50");

    @Autowired
    private MockMvc mvc;

    @MockitoBean
    private PaymentService paymentService;

    @MockitoBean
    private TransactionHistoryService historyService;

    @Test
    void approvedSpendReturns201WithTransaction() throws Exception {
        Transaction transaction = transaction(TransactionType.SPEND);
        when(paymentService.spend(CARD_ID, AMOUNT, "key-1"))
                .thenReturn(new PaymentResult.Approved(transaction, eur("89.50")));

        mvc.perform(pay("spend", "10.50"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.transaction.id").value(transaction.id().toString()))
                .andExpect(jsonPath("$.transaction.cardId").value(CARD_ID.toString()))
                .andExpect(jsonPath("$.transaction.type").value("SPEND"))
                .andExpect(jsonPath("$.transaction.amount").value(10.50))
                .andExpect(jsonPath("$.transaction.currency").value("EUR"))
                .andExpect(jsonPath("$.transaction.status").value("SUCCESSFUL"))
                .andExpect(jsonPath("$.transaction.declineReason").doesNotExist())
                .andExpect(jsonPath("$.newBalance").value(89.50));
    }

    @Test
    void approvedTopUpReturns201WithTransaction() throws Exception {
        when(paymentService.topUp(CARD_ID, AMOUNT, "key-1"))
                .thenReturn(new PaymentResult.Approved(
                        transaction(TransactionType.TOP_UP), eur("110.50")));

        mvc.perform(pay("top-ups", "10.50"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.transaction.type").value("TOP_UP"))
                .andExpect(jsonPath("$.newBalance").value(110.50));
    }

    @ParameterizedTest
    @EnumSource(DeclineReason.class)
    void declineReturns422WithReasonAndTransactionId(DeclineReason reason) throws Exception {
        UUID transactionId = UUID.randomUUID();
        when(paymentService.spend(any(), any(), any())).thenReturn(new PaymentResult.Declined(reason, transactionId));
        when(paymentService.topUp(any(), any(), any())).thenReturn(new PaymentResult.Declined(reason, transactionId));

        for (String path : new String[] {"spend", "top-ups"}) {
            mvc.perform(pay(path, "10.50"))
                    .andExpect(status().isUnprocessableContent())
                    .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                    .andExpect(jsonPath("$.type").value("urn:virtual-card:problem:payment-declined"))
                    .andExpect(jsonPath("$.status").value(422))
                    .andExpect(jsonPath("$.declineReason").value(reason.name()))
                    .andExpect(jsonPath("$.transactionId").value(transactionId.toString()));
        }
    }

    @ParameterizedTest
    @CsvSource({
        "spend, 0, greater than 0",
        "spend, -1, greater than 0",
        "spend, 1.001, numeric value out of bounds",
        "spend, 100.01, must be at most 100.00",
        "spend, null, must not be null",
        "top-ups, 0, greater than 0",
        "top-ups, -1, greater than 0",
        "top-ups, 1.001, numeric value out of bounds",
        "top-ups, 200.01, must be at most 200.00",
        "top-ups, null, must not be null"
    })
    void rejectsInvalidAmount(String path, String amount, String message) throws Exception {
        mvc.perform(pay(path, amount))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.errors[*].field", hasItem("amount")))
                .andExpect(jsonPath("$.errors[*].message", hasItem(containsString(message))));

        verifyNoInteractions(paymentService);
    }

    @ParameterizedTest
    @ValueSource(strings = {"spend", "top-ups"})
    void passesTheRequestedCurrencyToTheService(String path) throws Exception {
        PaymentResult approved = new PaymentResult.Approved(transaction(TransactionType.SPEND), eur("1"));
        when(paymentService.spend(any(), any(), any())).thenReturn(approved);
        when(paymentService.topUp(any(), any(), any())).thenReturn(approved);

        mvc.perform(pay(path, "{\"amount\":10.5,\"currency\":\"USD\"}", "key-1"))
                .andExpect(status().isCreated());

        if (path.equals("spend")) {
            verify(paymentService).spend(CARD_ID, usd("10.50"), "key-1");
        } else {
            verify(paymentService).topUp(CARD_ID, usd("10.50"), "key-1");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"spend", "top-ups"})
    void requiresCurrency(String path) throws Exception {
        mvc.perform(pay(path, "{\"amount\":1}", "key-1"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[*].field", hasItem("currency")))
                .andExpect(jsonPath("$.errors[*].message", hasItem(containsString("must not be null"))));

        verifyNoInteractions(paymentService);
    }

    @ParameterizedTest
    @CsvSource({"spend, JPY", "spend, eur", "top-ups, XXX"})
    void rejectsUnsupportedCurrency(String path, String currency) throws Exception {
        mvc.perform(pay(path, "{\"amount\":1,\"currency\":\"" + currency + "\"}", "key-1"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));

        verifyNoInteractions(paymentService);
    }

    @ParameterizedTest
    @CsvSource({"spend, 0.01", "spend, 100.00", "top-ups, 0.01", "top-ups, 200.00"})
    void acceptsTheSmallestAmountAndTheConfiguredMaximum(String path, String amount) throws Exception {
        PaymentResult approved = new PaymentResult.Approved(transaction(TransactionType.SPEND), eur("1"));
        when(paymentService.spend(any(), any(), any())).thenReturn(approved);
        when(paymentService.topUp(any(), any(), any())).thenReturn(approved);

        mvc.perform(pay(path, amount)).andExpect(status().isCreated());
    }

    @ParameterizedTest
    @ValueSource(strings = {"spend", "top-ups"})
    void requiresIdempotencyKey(String path) throws Exception {
        mvc.perform(post("/api/v1/cards/{id}/" + path, CARD_ID)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":1}"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));

        verifyNoInteractions(paymentService);
    }

    @Test
    void mapsUnknownCardTo404AndKeyConflictTo409() throws Exception {
        when(paymentService.spend(any(), any(), any())).thenThrow(new CardNotFoundException(CARD_ID));
        when(paymentService.topUp(any(), any(), any())).thenThrow(new IdempotencyConflictException("key-1"));

        mvc.perform(pay("spend", "1")).andExpect(status().isNotFound());
        mvc.perform(pay("top-ups", "1")).andExpect(status().isConflict());
    }

    @Test
    void listReturnsRequestedPage() throws Exception {
        Transaction declined = new Transaction(
                UUID.randomUUID(),
                CARD_ID,
                TransactionType.SPEND,
                AMOUNT,
                TransactionStatus.DECLINED,
                DeclineReason.INSUFFICIENT_FUNDS,
                Instant.EPOCH);
        when(historyService.list(CARD_ID, 2, 5)).thenReturn(List.of(declined));

        mvc.perform(get("/api/v1/cards/{id}/transactions?page=2&size=5", CARD_ID))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.page").value(2))
                .andExpect(jsonPath("$.size").value(5))
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].declineReason").value("INSUFFICIENT_FUNDS"));
    }

    @Test
    void listDefaultsToTheConfiguredPageSize() throws Exception {
        when(historyService.list(CARD_ID, 0, 15)).thenReturn(List.of());

        mvc.perform(get("/api/v1/cards/{id}/transactions", CARD_ID))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.size").value(15));
    }

    @Test
    void listAcceptsTheConfiguredMaximumPageSize() throws Exception {
        when(historyService.list(CARD_ID, 0, 50)).thenReturn(List.of());

        mvc.perform(get("/api/v1/cards/{id}/transactions?size=50", CARD_ID))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.size").value(50));
    }

    @ParameterizedTest
    @CsvSource({"page=-1, page, greater than or equal to 0", "size=0, size, greater than or equal to 1", "size=51, size, must be at most 50"})
    void listRejectsInvalidPaging(String query, String field, String message) throws Exception {
        mvc.perform(get("/api/v1/cards/" + CARD_ID + "/transactions?" + query))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[*].field", hasItem(field)))
                .andExpect(jsonPath("$.errors[*].message", hasItem(containsString(message))));

        verifyNoInteractions(historyService);
    }

    private static MockHttpServletRequestBuilder pay(String path, String amount) {
        return pay(path, "{\"amount\":" + amount + ",\"currency\":\"EUR\"}", "key-1");
    }

    private static MockHttpServletRequestBuilder pay(String path, String body, String key) {
        return post("/api/v1/cards/{id}/" + path, CARD_ID)
                .header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body);
    }

    private static Transaction transaction(TransactionType type) {
        return new Transaction(
                UUID.randomUUID(), CARD_ID, type, AMOUNT, TransactionStatus.SUCCESSFUL, null, Instant.EPOCH);
    }
}
