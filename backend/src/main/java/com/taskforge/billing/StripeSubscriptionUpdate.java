package com.taskforge.billing;

import com.taskforge.billing.entity.SubscriptionStatus;

import java.time.Instant;
import java.util.UUID;

/**
 * What a Stripe subscription event says, already translated into our terms by
 * {@link StripeWebhookHandler}. Keeps BillingService free of Stripe SDK types, so its
 * state rules can be unit-tested with plain values.
 */
public record StripeSubscriptionUpdate(
        String stripeSubscriptionId,
        UUID tenantId,
        String planName,
        SubscriptionStatus status,
        Instant periodStart,
        Instant periodEnd
) {}
