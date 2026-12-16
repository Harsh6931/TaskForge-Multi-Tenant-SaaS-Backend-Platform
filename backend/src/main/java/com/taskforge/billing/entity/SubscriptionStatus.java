package com.taskforge.billing.entity;

/**
 * SubscriptionStatus — lifecycle states of a tenant's billing subscription.
 *
 * <p><b>State transitions:</b>
 * <pre>
 *  (signup) ──► ACTIVE ──► PAST_DUE ──► ACTIVE   (payment retried and succeeded)
 *                    │                └──► CANCELLED (Stripe gives up retrying)
 *                    └──────────────────► CANCELLED  (tenant explicitly cancels)
 * </pre>
 *
 * <p><b>What each state means operationally:</b>
 * <ul>
 *   <li>{@code ACTIVE}    — Subscription is paid and in good standing. All plan limits apply normally.</li>
 *   <li>{@code PAST_DUE}  — Payment failed; Stripe is retrying over a grace period (typically 3–8 days).
 *                           Access is preserved during this window — do NOT revoke plan limits yet.
 *                           Set by {@link com.taskforge.billing.BillingService#onPaymentFailed}.</li>
 *   <li>{@code CANCELLED} — Subscription ended (either user cancelled or Stripe gave up retrying).
 *                           Tenant's {@code plan_id} is downgraded back to FREE.
 *                           Set by {@link com.taskforge.billing.BillingService#onSubscriptionCancelled}.</li>
 * </ul>
 *
 * <p><b>Interview talking point:</b>
 * "I don't revoke plan access on the first payment failure — Stripe has a configurable retry
 * period (Smart Retries). I only downgrade the tenant on {@code customer.subscription.deleted},
 * which fires after all retries are exhausted. This avoids false-positive service disruptions
 * for a momentary card issue."
 */
public enum SubscriptionStatus {
    ACTIVE,
    PAST_DUE,
    CANCELLED
}
