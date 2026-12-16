package com.taskforge.billing.dto;

import java.time.Instant;
import java.util.UUID;

/**
 * The tenant's current billing state (GET /billing/subscription).
 *
 * <p>{@code planName} is the plan whose limits are enforced right now. A tenant on the
 * FREE plan has no Stripe subscription, so {@code subscriptionId} and the period
 * dates are null. A PAST_DUE tenant keeps its paid plan during Stripe's retry window.
 */
public record SubscriptionResponse(
        UUID subscriptionId,
        String planName,
        String status,
        Instant currentPeriodStart,
        Instant currentPeriodEnd
) {}
