package com.taskforge.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Stripe settings from {@code app.stripe.*} in application.yml (values from env vars).
 *
 * <p>Deliberately NOT copied into the static {@code Stripe.apiKey}: the SDK client is
 * built from these values in {@link com.taskforge.billing.StripeSdkCheckoutGateway},
 * so no global mutable state exists and tests can swap the gateway for a fake.
 */
@Getter
@Setter
@ConfigurationProperties(prefix = "app.stripe")
public class StripeProperties {

    /** Secret API key (sk_test_...) — used to create Checkout Sessions. */
    private String secretKey;

    /** Signing secret of the webhook endpoint (whsec_...) — used to verify webhooks. */
    private String webhookSecret;

    /** Where Stripe sends the browser after a successful payment. */
    private String successUrl;

    /** Where Stripe sends the browser if the user abandons checkout. */
    private String cancelUrl;
}
