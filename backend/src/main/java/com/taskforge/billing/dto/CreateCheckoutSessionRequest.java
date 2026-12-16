package com.taskforge.billing.dto;

import jakarta.validation.constraints.NotNull;

import java.util.UUID;

public record CreateCheckoutSessionRequest(
        @NotNull(message = "planId is required") UUID planId
) {}
