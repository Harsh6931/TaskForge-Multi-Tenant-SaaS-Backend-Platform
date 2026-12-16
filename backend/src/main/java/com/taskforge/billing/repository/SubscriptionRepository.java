package com.taskforge.billing.repository;

import com.taskforge.billing.entity.Subscription;
import com.taskforge.billing.entity.SubscriptionStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Optional;
import java.util.UUID;

/**
 * SubscriptionRepository — data access for the {@link Subscription} entity.
 *
 * <p><b>RLS note:</b>
 * {@code subscriptions} is RLS-protected (V7 migration). Queries automatically scope
 * to the current tenant via {@code current_setting('app.current_tenant_id')::uuid}.
 * However, the webhook handler operates <em>outside</em> the normal request context
 * (Stripe calls it, not a logged-in user), so {@link #findByStripeSubscriptionId}
 * relies on the Stripe subscription ID rather than tenant session state.
 *
 * <p><b>Why only one ACTIVE subscription per tenant?</b>
 * A tenant cannot simultaneously subscribe to two paid plans — upgrading/downgrading
 * replaces the existing subscription (Stripe handles the proration). The
 * {@code findByTenantIdAndStatus(tenantId, ACTIVE)} query asserts this invariant
 * by returning at most one result.
 */
@Repository
public interface SubscriptionRepository extends JpaRepository<Subscription, UUID> {

    /**
     * Find the single active subscription for a tenant.
     *
     * <p>Called by {@link com.taskforge.billing.BillingService#getActivePlanForTenant}
     * and {@code GET /billing/subscription} to surface the current plan details.
     *
     * @param tenantId the tenant to look up
     * @param status   typically {@link SubscriptionStatus#ACTIVE}
     * @return the active subscription, or empty if the tenant has none (e.g., brand-new tenant)
     */
    Optional<Subscription> findByTenantIdAndStatus(UUID tenantId, SubscriptionStatus status);

    /**
     * Find a subscription by Stripe's subscription ID.
     *
     * <p>Used exclusively by the webhook handler — when Stripe fires
     * {@code customer.subscription.updated} or {@code customer.subscription.deleted},
     * the payload contains the Stripe subscription ID. This method maps it back to
     * the internal subscription row so the handler can update status and plan.
     *
     * <p><b>Why this method exists despite RLS:</b>
     * The webhook arrives from Stripe's servers with no user session.
     * {@link com.taskforge.tenant.TenantConnectionInterceptor} sets
     * {@code app.current_tenant_id} from the JWT — but the webhook has no JWT.
     * This query may need to run in a context where the tenant session variable
     * is not set; in that case, the {@code BillingService} must temporarily bypass
     * RLS by setting the session variable from the Stripe metadata before querying.
     *
     * @param stripeSubscriptionId Stripe's subscription identifier (e.g., {@code sub_1AbcXyz...})
     * @return the matching subscription, or empty if not found
     */
    Optional<Subscription> findByStripeSubscriptionId(String stripeSubscriptionId);

    /**
     * The tenant's live (not cancelled) subscription, newest period first. "First"
     * because history accumulates: cancelled rows stay for the audit trail.
     */
    Optional<Subscription> findFirstByTenantIdAndStatusNotOrderByCurrentPeriodEndDesc(
            UUID tenantId, SubscriptionStatus excludedStatus);
}
