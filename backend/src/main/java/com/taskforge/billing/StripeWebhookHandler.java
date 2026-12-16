package com.taskforge.billing;

import com.stripe.exception.EventDataObjectDeserializationException;
import com.stripe.exception.SignatureVerificationException;
import com.stripe.model.Event;
import com.stripe.model.EventDataObjectDeserializer;
import com.stripe.model.Invoice;
import com.stripe.model.StripeObject;
import com.stripe.net.Webhook;
import com.taskforge.billing.entity.Subscription;
import com.taskforge.billing.entity.SubscriptionStatus;
import com.taskforge.billing.repository.SubscriptionRepository;
import com.taskforge.common.exception.InvalidStripeSignatureException;
import com.taskforge.config.StripeProperties;
import com.taskforge.tenant.DbSessionContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * StripeWebhookHandler — turns signed Stripe events into billing state changes,
 * exactly once per event.
 *
 * <p><b>1. Authenticity.</b> The endpoint is public (Stripe has no JWT), so the
 * {@code Stripe-Signature} header — an HMAC of the raw body with our webhook secret,
 * plus a timestamp — is the only proof the request came from Stripe. Events older than
 * 5 minutes are rejected too, so a captured request can't be replayed later.
 *
 * <p><b>2. Exactly-once.</b> Stripe delivers at-least-once: the same event can arrive
 * twice. The event ID is recorded with
 * {@code INSERT ... ON CONFLICT DO NOTHING} — 1 row inserted means first delivery,
 * 0 means duplicate (skip and still answer 200, so Stripe stops retrying). The insert
 * runs in the SAME transaction as the state change:
 * <ul>
 *   <li>if processing fails, the event ID rolls back with it, Stripe retries, and the
 *       retry is processed (recording first in a separate step would mark a failed
 *       event as done and lose it forever);</li>
 *   <li>if two deliveries race, the second INSERT waits on the first's uncommitted row
 *       and then inserts nothing.</li>
 * </ul>
 * (Catching a duplicate-key exception instead would not work in PostgreSQL: a failed
 * statement aborts the whole transaction.)
 *
 * <p><b>3. Tenant context.</b> No tenant is bound for a webhook, so RLS would hide every
 * subscription. Created/updated events name the tenant in metadata; deleted and
 * payment-failed events are matched by Stripe subscription ID through a narrow lookup
 * policy, and the row's tenant is then bound for the update.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class StripeWebhookHandler {

    static final String MARK_PROCESSED_SQL =
            "INSERT INTO processed_stripe_events (event_id, processed_at) VALUES (?, now()) "
                    + "ON CONFLICT (event_id) DO NOTHING";

    /** Stripe's recommended maximum age of a signed webhook, in seconds. */
    static final long SIGNATURE_TOLERANCE_SECONDS = 300;

    private final StripeProperties       props;
    private final BillingService         billingService;
    private final SubscriptionRepository subscriptionRepository;
    private final DbSessionContext       dbSessionContext;
    private final JdbcTemplate           jdbcTemplate;
    private final Clock                  clock;

    @Transactional
    public void handle(String payload, String signatureHeader) {
        Event event = verify(payload, signatureHeader);

        if (jdbcTemplate.update(MARK_PROCESSED_SQL, event.getId()) == 0) {
            log.info("Stripe event {} ({}) already processed — skipping duplicate delivery",
                    event.getId(), event.getType());
            return;
        }

        switch (event.getType()) {
            case "customer.subscription.created",
                 "customer.subscription.updated" -> onSubscriptionChanged(stripeSubscription(event));
            case "customer.subscription.deleted" -> onSubscriptionDeleted(stripeSubscription(event));
            case "invoice.payment_failed"        -> onPaymentFailed((Invoice) dataObject(event));
            default -> log.debug("Ignoring Stripe event type {}", event.getType());
        }
    }

    // ── Event handlers ───────────────────────────────────────────────────────

    private void onSubscriptionChanged(com.stripe.model.Subscription s) {
        Map<String, String> meta = s.getMetadata();
        String tenantId = meta == null ? null : meta.get(StripeSdkCheckoutGateway.META_TENANT_ID);
        String planName = meta == null ? null : meta.get(StripeSdkCheckoutGateway.META_PLAN_NAME);
        if (tenantId == null || planName == null) {
            // Not created through our checkout (e.g. made by hand in the dashboard).
            log.warn("Stripe subscription {} has no tenant_id/plan_name metadata — ignored", s.getId());
            return;
        }

        UUID tenant = UUID.fromString(tenantId);
        dbSessionContext.bindTenant(tenant);
        billingService.applyStripeSubscription(new StripeSubscriptionUpdate(
                s.getId(), tenant, planName, mapStatus(s.getStatus()),
                epochSeconds(s.getCurrentPeriodStart(), "current_period_start", s.getId()),
                epochSeconds(s.getCurrentPeriodEnd(), "current_period_end", s.getId())));
    }

    private void onSubscriptionDeleted(com.stripe.model.Subscription s) {
        findForWebhook(s.getId()).ifPresentOrElse(
                billingService::cancel,
                () -> log.warn("customer.subscription.deleted for unknown subscription {}", s.getId()));
    }

    private void onPaymentFailed(Invoice invoice) {
        String stripeSubscriptionId = invoice.getSubscription();
        if (stripeSubscriptionId == null) {
            return; // one-off invoice, not a subscription renewal
        }
        findForWebhook(stripeSubscriptionId).ifPresentOrElse(
                billingService::markPastDue,
                () -> log.warn("invoice.payment_failed for unknown subscription {}", stripeSubscriptionId));
    }

    // ── Helpers ──────────────────────────────────────────────────────────────

    private Event verify(String payload, String signatureHeader) {
        if (signatureHeader == null || signatureHeader.isBlank()) {
            throw new InvalidStripeSignatureException();
        }
        try {
            return Webhook.constructEvent(payload, signatureHeader, props.getWebhookSecret(),
                    SIGNATURE_TOLERANCE_SECONDS, clock);
        } catch (SignatureVerificationException e) {
            throw new InvalidStripeSignatureException();
        }
    }

    /** Finds our row by Stripe ID (lookup policy), then binds its tenant for the update. */
    private Optional<Subscription> findForWebhook(String stripeSubscriptionId) {
        dbSessionContext.bindStripeSubscriptionId(stripeSubscriptionId);
        return subscriptionRepository.findByStripeSubscriptionId(stripeSubscriptionId)
                .map(sub -> {
                    dbSessionContext.bindTenant(sub.getTenantId());
                    return sub;
                });
    }

    private com.stripe.model.Subscription stripeSubscription(Event event) {
        return (com.stripe.model.Subscription) dataObject(event);
    }

    /**
     * Stripe sends events in the account's API version, which may differ from the one
     * this SDK is pinned to; {@code getObject()} is then empty. The fields we read
     * (status, metadata, period dates, invoice.subscription) are stable across those
     * versions, so fall back to lenient deserialisation.
     */
    private StripeObject dataObject(Event event) {
        EventDataObjectDeserializer deserializer = event.getDataObjectDeserializer();
        return deserializer.getObject().orElseGet(() -> {
            try {
                return deserializer.deserializeUnsafe();
            } catch (EventDataObjectDeserializationException e) {
                throw new IllegalStateException("Cannot read data of Stripe event " + event.getId(), e);
            }
        });
    }

    /**
     * Stripe status → ours. Only active/trialing grant the paid plan. "incomplete"
     * (first payment not done yet), past_due, unpaid and paused all map to PAST_DUE, which
     * never upgrades a tenant and never downgrades one.
     */
    static SubscriptionStatus mapStatus(String stripeStatus) {
        return switch (stripeStatus == null ? "" : stripeStatus) {
            case "active", "trialing"             -> SubscriptionStatus.ACTIVE;
            case "canceled", "incomplete_expired" -> SubscriptionStatus.CANCELLED;
            default                               -> SubscriptionStatus.PAST_DUE;
        };
    }

    private static Instant epochSeconds(Long seconds, String field, String subscriptionId) {
        if (seconds == null) {
            throw new IllegalStateException("Stripe subscription " + subscriptionId + " has no " + field);
        }
        return Instant.ofEpochSecond(seconds);
    }
}
