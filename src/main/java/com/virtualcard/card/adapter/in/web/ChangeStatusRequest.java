package com.virtualcard.card.adapter.in.web;

import com.virtualcard.card.domain.CardStatus;
import jakarta.validation.constraints.NotNull;

record ChangeStatusRequest(@NotNull CardStatus status) {}
