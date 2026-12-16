package com.taskforge.billing;

import java.util.UUID;

/**
 * The one call TaskForge makes TO Stripe: create a hosted checkout page.
 *
 * <p>An interface so the rest of billing never touches the Stripe SDK directly, and so
 * tests can replace it — no network, no real Stripe account needed to run the suite.
 */
public interface StripeCheckoutGateway {

    /**
     * Creates a Stripe Checkout Session for a monthly subscription and returns its URL.
     *
     * @param planName   our plan name (e.g. "PRO") — written into subscription metadata
     * @param priceCents monthly price in USD cents
     * @param tenantId   written into subscription metadata so webhooks know whose it is
     */
    String createSubscriptionCheckout(String planName, int priceCents, UUID tenantId);
}
