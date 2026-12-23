package com.virtualcard.transaction.adapter.in.web;

import com.virtualcard.card.domain.DeclineReason;
import com.virtualcard.common.adapter.in.web.Problems;
import com.virtualcard.common.domain.Money;
import com.virtualcard.transaction.application.PaymentResult;
import com.virtualcard.transaction.application.PaymentService;
import com.virtualcard.transaction.application.TransactionHistoryService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Transactions")
@RestController
@RequestMapping("/api/v1/cards/{cardId}")
class TransactionController {

    private final PaymentService paymentService;
    private final TransactionHistoryService historyService;

    TransactionController(PaymentService paymentService, TransactionHistoryService historyService) {
        this.paymentService = paymentService;
        this.historyService = historyService;
    }

    @Operation(summary = "Spend from a card")
    @ApiResponse(
            responseCode = "201",
            description = "Approved",
            content = @Content(schema = @Schema(implementation = PaymentResponse.class)))
    @ApiResponse(
            responseCode = "422",
            description = "Declined; `declineReason` says why, and the declined transaction is in the history",
            content =
                    @Content(
                            mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                            schema = @Schema(implementation = ProblemDetail.class)))
    @PostMapping("/spend")
    ResponseEntity<Object> spend(
            @PathVariable UUID cardId,
            @RequestHeader("Idempotency-Key") @NotBlank @Size(max = 255) String idempotencyKey,
            @Valid @RequestBody SpendRequest request) {
        return toResponse(paymentService.spend(cardId, new Money(request.amount(), request.currency()), idempotencyKey));
    }

    @Operation(summary = "Top up a card")
    @ApiResponse(
            responseCode = "201",
            description = "Approved",
            content = @Content(schema = @Schema(implementation = PaymentResponse.class)))
    @ApiResponse(
            responseCode = "422",
            description = "Declined; `declineReason` says why, and the declined transaction is in the history",
            content =
                    @Content(
                            mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                            schema = @Schema(implementation = ProblemDetail.class)))
    @PostMapping("/top-ups")
    ResponseEntity<Object> topUp(
            @PathVariable UUID cardId,
            @RequestHeader("Idempotency-Key") @NotBlank @Size(max = 255) String idempotencyKey,
            @Valid @RequestBody TopUpRequest request) {
        return toResponse(paymentService.topUp(cardId, new Money(request.amount(), request.currency()), idempotencyKey));
    }

    @Operation(summary = "List a card's transactions, newest first")
    @GetMapping("/transactions")
    TransactionPageResponse list(
            @PathVariable UUID cardId,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "${virtual-card.history.default-page-size}") @Min(1) @WithinMaxPageSize
                    int size) {
        return TransactionPageResponse.from(historyService.list(cardId, page, size), page, size);
    }

    private static ResponseEntity<Object> toResponse(PaymentResult result) {
        return switch (result) {
            case PaymentResult.Approved approved ->
                ResponseEntity.status(HttpStatus.CREATED).body(PaymentResponse.from(approved));
            case PaymentResult.Declined declined ->
                ResponseEntity.status(HttpStatus.UNPROCESSABLE_CONTENT).body(toProblem(declined));
        };
    }

    private static ProblemDetail toProblem(PaymentResult.Declined declined) {
        ProblemDetail problem = Problems.of(
                HttpStatus.UNPROCESSABLE_CONTENT, "payment-declined", "Payment declined", describe(declined.reason()));
        problem.setProperty("declineReason", declined.reason());
        problem.setProperty("transactionId", declined.transactionId());
        return problem;
    }

    private static String describe(DeclineReason reason) {
        return switch (reason) {
            case INSUFFICIENT_FUNDS -> "The card does not have enough funds";
            case CARD_NOT_ACTIVE -> "The card is not active";
            case CARD_EXPIRED -> "The card has expired";
            case CURRENCY_MISMATCH -> "The payment is not in the card's currency";
            case TOP_UP_NOT_ALLOWED -> "This type of card cannot be topped up";
        };
    }
}
