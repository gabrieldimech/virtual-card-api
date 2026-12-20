package com.virtualcard.card.api;

import com.virtualcard.card.domain.CardStatus;
import jakarta.validation.constraints.NotNull;

record ChangeStatusRequest(@NotNull CardStatus status) {}
