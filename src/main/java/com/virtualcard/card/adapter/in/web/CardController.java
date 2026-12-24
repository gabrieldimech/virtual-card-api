package com.virtualcard.card.adapter.in.web;

import com.virtualcard.card.application.CardService;
import com.virtualcard.card.application.CreateCardCommand;
import com.virtualcard.card.domain.Card;
import com.virtualcard.common.domain.Money;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.net.URI;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Cards")
@RestController
@RequestMapping("/api/v1/cards")
class CardController {

    private final CardService cardService;

    CardController(CardService cardService) {
        this.cardService = cardService;
    }

    @Operation(summary = "Create a card")
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    ResponseEntity<CardResponse> create(
            @RequestHeader("Idempotency-Key") @NotBlank @Size(max = 255) String idempotencyKey,
            @Valid @RequestBody CreateCardRequest request) {
        Card card = cardService.createCard(
                new CreateCardCommand(
                        request.cardholderName(),
                        request.type(),
                        new Money(request.initialBalance(), request.currency())), idempotencyKey);
        return ResponseEntity.created(URI.create("/api/v1/cards/" + card.id())).body(CardResponse.from(card));
    }

    @Operation(summary = "Get a card and its current balance")
    @GetMapping("/{cardId}")
    CardResponse get(@PathVariable UUID cardId) {
        return CardResponse.from(cardService.getCard(cardId));
    }

    @Operation(
            summary = "Block, unblock or close a card",
            description = "A closed card cannot be reopened, and an expired one cannot be unblocked. Setting the current status again changes nothing.")
    @PatchMapping("/{cardId}/status")
    CardResponse changeStatus(@PathVariable UUID cardId, @Valid @RequestBody ChangeStatusRequest request) {
        return CardResponse.from(cardService.changeStatus(cardId, request.status()));
    }
}
