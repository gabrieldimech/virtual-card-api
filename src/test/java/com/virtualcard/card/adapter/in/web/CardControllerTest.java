package com.virtualcard.card.adapter.in.web;

import static com.virtualcard.common.domain.MoneyFixtures.eur;
import static com.virtualcard.common.domain.MoneyFixtures.usd;
import static org.hamcrest.Matchers.hasItem;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.virtualcard.card.application.CardService;
import com.virtualcard.card.application.CreateCardCommand;
import com.virtualcard.card.domain.Card;
import com.virtualcard.card.domain.CardNotFoundException;
import com.virtualcard.card.domain.CardStatus;
import com.virtualcard.card.domain.CardType;
import com.virtualcard.card.domain.InvalidStatusTransitionException;
import com.virtualcard.idempotency.domain.IdempotencyConflictException;
import java.time.Instant;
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

@WebMvcTest(CardController.class)
@TestPropertySource(properties = "virtual-card.limits.max-initial-balance=500.00")
class CardControllerTest {

    private static final UUID ID = UUID.randomUUID();
    private static final Instant NOW = Instant.parse("2026-01-01T10:00:00Z");
    private static final String VALID_BODY = "{\"cardholderName\":\"Test Cardholder\",\"initialBalance\":100.50}";

    @Autowired
    private MockMvc mvc;

    @MockitoBean
    private CardService cardService;

    @Test
    void createReturns201WithLocation() throws Exception {
        when(cardService.createCard(new CreateCardCommand("Test Cardholder", CardType.STANDARD, eur("100.50")), "key-1"))
                .thenReturn(card(CardStatus.ACTIVE));

        mvc.perform(create(VALID_BODY))
                .andExpect(status().isCreated())
                .andExpect(header().string("Location", "/api/v1/cards/" + ID))
                .andExpect(jsonPath("$.id").value(ID.toString()))
                .andExpect(jsonPath("$.cardholderName").value("Test Cardholder"))
                .andExpect(jsonPath("$.balance").value(100.50))
                .andExpect(jsonPath("$.currency").value("EUR"))
                .andExpect(jsonPath("$.type").value("STANDARD"))
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andExpect(jsonPath("$.createdAt").value("2026-01-01T10:00:00Z"))
                .andExpect(jsonPath("$.expiresAt").value("2029-01-01T10:00:00Z"));
    }

    @Test
    void createInTheRequestedCurrency() throws Exception {
        when(cardService.createCard(new CreateCardCommand("Test Cardholder", CardType.STANDARD, usd("100.50")), "key-1"))
                .thenReturn(card(CardStatus.ACTIVE));

        mvc.perform(create("{\"cardholderName\":\"Test Cardholder\",\"initialBalance\":100.50,\"currency\":\"USD\"}"))
                .andExpect(status().isCreated());

        verify(cardService).createCard(new CreateCardCommand("Test Cardholder", CardType.STANDARD, usd("100.50")), "key-1");
    }

    @Test
    void createSingleUseCard() throws Exception {
        CreateCardCommand command = new CreateCardCommand("Test Cardholder", CardType.SINGLE_USE, eur("25.00"));
        when(cardService.createCard(command, "key-1")).thenReturn(card(CardStatus.ACTIVE));

        mvc.perform(create("{\"cardholderName\":\"Test Cardholder\",\"initialBalance\":25,\"type\":\"SINGLE_USE\"}"))
                .andExpect(status().isCreated());

        verify(cardService).createCard(command, "key-1");
    }

    @Test
    void createRejectsSingleUseCardWithoutFunds() throws Exception {
        mvc.perform(create("{\"cardholderName\":\"A\",\"initialBalance\":0,\"type\":\"SINGLE_USE\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[*].message", hasItem("must be greater than 0 for this card type")));

        verifyNoInteractions(cardService);
    }

    @ParameterizedTest
    @ValueSource(strings = {"GIFT", "single_use", ""})
    void createRejectsUnknownType(String type) throws Exception {
        mvc.perform(create("{\"cardholderName\":\"A\",\"initialBalance\":1,\"type\":\"" + type + "\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));

        verifyNoInteractions(cardService);
    }

    @ParameterizedTest
    @ValueSource(strings = {"JPY", "usd", "", "123"})
    void createRejectsUnsupportedCurrency(String currency) throws Exception {
        mvc.perform(create("{\"cardholderName\":\"A\",\"initialBalance\":1,\"currency\":\"" + currency + "\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));

        verifyNoInteractions(cardService);
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "0.00", "500.00"})
    void createAcceptsZeroAndTheConfiguredMaximum(String balance) throws Exception {
        when(cardService.createCard(any(), any())).thenReturn(card(CardStatus.ACTIVE));

        mvc.perform(create("{\"cardholderName\":\"A\",\"initialBalance\":" + balance + "}"))
                .andExpect(status().isCreated());
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            textBlock =
                    """
                    {"cardholderName":"A"}                           | initialBalance
                    {"cardholderName":"A","initialBalance":-0.01}    | initialBalance
                    {"cardholderName":"A","initialBalance":1.001}    | initialBalance
                    {"cardholderName":"A","initialBalance":500.01}   | initialBalance
                    {"initialBalance":1}                             | cardholderName
                    {"cardholderName":"  ","initialBalance":1}       | cardholderName
                    """)
    void createRejectsInvalidBody(String body, String field) throws Exception {
        mvc.perform(create(body))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value("urn:virtual-card:problem:invalid-request"))
                .andExpect(jsonPath("$.errors[*].field", hasItem(field)));

        verifyNoInteractions(cardService);
    }

    @Test
    void createRejectsNameThatDoesNotFitTheColumn() throws Exception {
        String body = "{\"cardholderName\":\"" + "a".repeat(256) + "\",\"initialBalance\":1}";

        mvc.perform(create(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[*].field", hasItem("cardholderName")));
    }

    @Test
    void createRejectsMalformedJson() throws Exception {
        mvc.perform(create("{not json"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
    }

    @Test
    void createRequiresIdempotencyKey() throws Exception {
        mvc.perform(post("/api/v1/cards").contentType(MediaType.APPLICATION_JSON).content(VALID_BODY))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));

        verifyNoInteractions(cardService);
    }

    @Test
    void createRejectsBlankOrTooLongIdempotencyKey() throws Exception {
        for (String key : new String[] {" ", "k".repeat(256)}) {
            mvc.perform(post("/api/v1/cards")
                            .header("Idempotency-Key", key)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(VALID_BODY))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.errors[*].field", hasItem("Idempotency-Key")));
        }
    }

    @Test
    void createMapsKeyConflictTo409() throws Exception {
        when(cardService.createCard(any(), any())).thenThrow(new IdempotencyConflictException("key-1"));

        mvc.perform(create(VALID_BODY))
                .andExpect(status().isConflict())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value("urn:virtual-card:problem:idempotency-key-conflict"));
    }

    @Test
    void getReturnsCard() throws Exception {
        when(cardService.getCard(ID)).thenReturn(card(CardStatus.BLOCKED));

        mvc.perform(get("/api/v1/cards/{id}", ID))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("BLOCKED"));
    }

    @Test
    void getMapsUnknownCardTo404() throws Exception {
        when(cardService.getCard(ID)).thenThrow(new CardNotFoundException(ID));

        mvc.perform(get("/api/v1/cards/{id}", ID))
                .andExpect(status().isNotFound())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value("urn:virtual-card:problem:card-not-found"))
                .andExpect(jsonPath("$.detail").value("Card " + ID + " not found"));
    }

    @Test
    void getRejectsMalformedId() throws Exception {
        mvc.perform(get("/api/v1/cards/not-a-uuid"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
    }

    @Test
    void unexpectedErrorIs500WithoutInternalDetails() throws Exception {
        when(cardService.getCard(ID)).thenThrow(new IllegalStateException("secret table name"));

        mvc.perform(get("/api/v1/cards/{id}", ID))
                .andExpect(status().isInternalServerError())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.detail").value("An unexpected error occurred"));
    }

    @ParameterizedTest
    @EnumSource(CardStatus.class)
    void changeStatusReturnsCard(CardStatus target) throws Exception {
        when(cardService.changeStatus(ID, target)).thenReturn(card(target));

        mvc.perform(changeStatus("{\"status\":\"" + target + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value(target.name()));
    }

    @Test
    void changeStatusMapsInvalidTransitionTo409() throws Exception {
        when(cardService.changeStatus(ID, CardStatus.ACTIVE))
                .thenThrow(new InvalidStatusTransitionException(CardStatus.CLOSED, CardStatus.ACTIVE));

        mvc.perform(changeStatus("{\"status\":\"ACTIVE\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.type").value("urn:virtual-card:problem:invalid-status-transition"))
                .andExpect(jsonPath("$.detail").value("Card status cannot change from CLOSED to ACTIVE"));
    }

    @Test
    void changeStatusMapsUnknownCardTo404() throws Exception {
        when(cardService.changeStatus(ID, CardStatus.BLOCKED)).thenThrow(new CardNotFoundException(ID));

        mvc.perform(changeStatus("{\"status\":\"BLOCKED\"}")).andExpect(status().isNotFound());
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"status\":null}", "{\"status\":\"FROZEN\"}"})
    void changeStatusRejectsMissingOrUnknownStatus(String body) throws Exception {
        mvc.perform(changeStatus(body)).andExpect(status().isBadRequest());

        verifyNoInteractions(cardService);
    }

    private static MockHttpServletRequestBuilder create(String body) {
        return post("/api/v1/cards")
                .header("Idempotency-Key", "key-1")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body);
    }

    private static MockHttpServletRequestBuilder changeStatus(String body) {
        return patch("/api/v1/cards/{id}/status", ID)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body);
    }

    private static Card card(CardStatus status) {
        return new Card(ID, "Test Cardholder", CardType.STANDARD, eur("100.50"), status, NOW, NOW, Instant.parse("2029-01-01T10:00:00Z"));
    }
}
