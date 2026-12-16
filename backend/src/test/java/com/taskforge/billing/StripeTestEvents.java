package com.taskforge.billing;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HexFormat;
import java.util.UUID;

/**
 * Builds Stripe webhook payloads and signs them the way Stripe does, so tests exercise
 * the real signature check instead of mocking it away.
 *
 * <p>Stripe-Signature header: {@code t=<unix seconds>,v1=<hex HMAC-SHA256>} where the HMAC
 * key is the webhook secret and the message is {@code "<t>.<raw body>"}.
 */
public final class StripeTestEvents {

    public static final String SECRET = "whsec_test_secret_for_signing";
    public static final long PERIOD_START = 1_767_225_600L; // 2026-01-01T00:00:00Z
    public static final long PERIOD_END   = 1_769_904_000L; // 2026-02-01T00:00:00Z

    private StripeTestEvents() {}

    public static String sign(String payload) {
        return sign(payload, SECRET, Instant.now().getEpochSecond());
    }

    public static String sign(String payload, String secret, long timestamp) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] digest = mac.doFinal((timestamp + "." + payload).getBytes(StandardCharsets.UTF_8));
            return "t=" + timestamp + ",v1=" + HexFormat.of().formatHex(digest);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** customer.subscription.* event; pass tenantId/planName null to omit metadata. */
    public static String subscriptionEvent(String eventId, String type, String subscriptionId,
                                           String status, UUID tenantId, String planName) {
        String metadata = (tenantId == null || planName == null) ? "{}"
                : "{\"tenant_id\":\"" + tenantId + "\",\"plan_name\":\"" + planName + "\"}";
        String object = "{\"id\":\"" + subscriptionId + "\",\"object\":\"subscription\","
                + "\"status\":\"" + status + "\","
                + "\"current_period_start\":" + PERIOD_START + ",\"current_period_end\":" + PERIOD_END + ","
                + "\"metadata\":" + metadata + "}";
        return event(eventId, type, object);
    }

    /** invoice.payment_failed for a subscription renewal. */
    public static String paymentFailedEvent(String eventId, String subscriptionId) {
        String object = "{\"id\":\"in_" + eventId + "\",\"object\":\"invoice\","
                + "\"subscription\":\"" + subscriptionId + "\"}";
        return event(eventId, "invoice.payment_failed", object);
    }

    private static String event(String eventId, String type, String object) {
        return "{\"id\":\"" + eventId + "\",\"object\":\"event\",\"api_version\":\"2024-04-10\","
                + "\"created\":" + Instant.now().getEpochSecond() + ",\"livemode\":false,"
                + "\"type\":\"" + type + "\",\"data\":{\"object\":" + object + "}}";
    }
}
