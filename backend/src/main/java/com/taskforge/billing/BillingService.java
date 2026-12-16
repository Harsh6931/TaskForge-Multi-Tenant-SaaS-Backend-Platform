package com.taskforge.billing;

import com.taskforge.billing.dto.PlanResponse;
import com.taskforge.billing.dto.SubscriptionResponse;
import com.taskforge.billing.entity.Plan;
import com.taskforge.billing.entity.Subscription;
import com.taskforge.billing.entity.SubscriptionStatus;
import com.taskforge.billing.repository.PlanRepository;
import com.taskforge.billing.repository.SubscriptionRepository;
import com.taskforge.common.exception.ResourceNotFoundException;
import com.taskforge.tenant.entity.Tenant;
import com.taskforge.tenant.repository.TenantRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/**
 * BillingService — owns billing STATE: which plan a tenant is on, and how Stripe
 * subscription events change that. Enforcement of limits lives in {@link UsageGuard}.
 *
 * <p><b>Source of truth for limits:</b> {@code tenants.plan_id}. Subscriptions record the
 * billing history; the plan on the tenant row is what UsageGuard enforces. These rules
 * keep the two in step:
 * <ul>
 *   <li>ACTIVE    → tenant gets the subscription's plan (upgrade takes effect)</li>
 *   <li>PAST_DUE  → tenant keeps its current plan; Stripe is still retrying the card,
 *                   so we don't punish a customer for an expired card mid-retry</li>
 *   <li>CANCELLED → tenant drops to FREE. CANCELLED is terminal in Stripe (a cancelled
 *                   subscription can never become active again), so any later event
 *                   for it is a stale, out-of-order delivery and is ignored</li>
 * </ul>
 */
@Service
@Transactional
@RequiredArgsConstructor
@Slf4j
public class BillingService {

    static final String FREE_PLAN = "FREE";

    private final PlanRepository         planRepository;
    private final SubscriptionRepository subscriptionRepository;
    private final TenantRepository       tenantRepository;

    // ── Plans ────────────────────────────────────────────────────────────────

    /** The plan whose limits apply to this tenant. A tenant with no plan is on FREE. */
    @Transactional(readOnly = true)
    public Plan planFor(Tenant tenant) {
        if (tenant.getPlanId() == null) {
            return freePlan();
        }
        return planRepository.findById(tenant.getPlanId())
                .orElseThrow(() -> new IllegalStateException(
                        "Tenant " + tenant.getId() + " references missing plan " + tenant.getPlanId()));
    }

    @Transactional(readOnly = true)
    public Plan freePlan() {
        return planRepository.findByName(FREE_PLAN)
                .orElseThrow(() -> new IllegalStateException("FREE plan is missing — check the V9 seed migration"));
    }

    /** Pricing page — cheapest first. Public: no tenant data involved. */
    @Transactional(readOnly = true)
    public List<PlanResponse> listPlans() {
        return planRepository.findAll().stream()
                .sorted(Comparator.comparingInt(Plan::getPriceCents))
                .map(PlanResponse::from)
                .toList();
    }

    // ── Current state ────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public SubscriptionResponse currentSubscription(UUID tenantId) {
        Tenant tenant = tenantRepository.findById(tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("Tenant", tenantId));
        Plan plan = planFor(tenant);

        return subscriptionRepository
                .findFirstByTenantIdAndStatusNotOrderByCurrentPeriodEndDesc(tenantId, SubscriptionStatus.CANCELLED)
                .map(sub -> new SubscriptionResponse(sub.getId(), plan.getName(), sub.getStatus().name(),
                        sub.getCurrentPeriodStart(), sub.getCurrentPeriodEnd()))
                // No live Stripe subscription → on the FREE plan, which is always active.
                .orElseGet(() -> new SubscriptionResponse(null, plan.getName(),
                        SubscriptionStatus.ACTIVE.name(), null, null));
    }

    /** True if the tenant already pays through a live Stripe subscription. */
    @Transactional(readOnly = true)
    public boolean hasLivePaidSubscription(UUID tenantId) {
        return subscriptionRepository
                .findFirstByTenantIdAndStatusNotOrderByCurrentPeriodEndDesc(tenantId, SubscriptionStatus.CANCELLED)
                .isPresent();
    }

    // ── Stripe-driven transitions (called by StripeWebhookHandler) ───────────

    /**
     * customer.subscription.created / updated: insert or update our copy of the
     * subscription (one row per Stripe subscription ID), then sync the tenant's plan.
     */
    public void applyStripeSubscription(StripeSubscriptionUpdate update) {
        Plan plan = planRepository.findByName(update.planName())
                .orElseThrow(() -> new IllegalStateException(
                        "Stripe subscription " + update.stripeSubscriptionId()
                                + " names unknown plan '" + update.planName() + "'"));
        Tenant tenant = tenantRepository.findById(update.tenantId())
                .orElseThrow(() -> new ResourceNotFoundException("Tenant", update.tenantId()));

        Subscription sub = subscriptionRepository.findByStripeSubscriptionId(update.stripeSubscriptionId())
                .orElseGet(() -> Subscription.builder()
                        .tenant(tenant)
                        .stripeSubscriptionId(update.stripeSubscriptionId())
                        .build());

        if (sub.getStatus() == SubscriptionStatus.CANCELLED) {
            log.warn("Ignoring {} for already-cancelled Stripe subscription {} (out-of-order delivery)",
                    update.status(), update.stripeSubscriptionId());
            return;
        }

        sub.setPlan(plan);
        sub.setStatus(update.status());
        sub.setCurrentPeriodStart(update.periodStart());
        sub.setCurrentPeriodEnd(update.periodEnd());
        subscriptionRepository.save(sub);

        switch (update.status()) {
            case ACTIVE    -> changeTenantPlan(tenant, plan);
            case CANCELLED -> changeTenantPlan(tenant, freePlan());
            case PAST_DUE  -> log.info("Subscription {} is PAST_DUE — tenant {} keeps its plan while Stripe retries",
                    update.stripeSubscriptionId(), tenant.getId());
        }
    }

    /** customer.subscription.deleted: the subscription has ended — back to FREE. */
    public void cancel(Subscription sub) {
        if (sub.getStatus() == SubscriptionStatus.CANCELLED) {
            return;
        }
        sub.setStatus(SubscriptionStatus.CANCELLED);
        subscriptionRepository.save(sub);

        Tenant tenant = tenantRepository.findById(sub.getTenantId())
                .orElseThrow(() -> new ResourceNotFoundException("Tenant", sub.getTenantId()));
        changeTenantPlan(tenant, freePlan());
    }

    /**
     * invoice.payment_failed: mark PAST_DUE but do NOT downgrade. Stripe retries the
     * card for days; the downgrade happens only if it finally gives up and sends
     * customer.subscription.deleted.
     */
    public void markPastDue(Subscription sub) {
        if (sub.getStatus() != SubscriptionStatus.ACTIVE) {
            return;
        }
        sub.setStatus(SubscriptionStatus.PAST_DUE);
        subscriptionRepository.save(sub);
        log.info("Payment failed — subscription {} is now PAST_DUE", sub.getStripeSubscriptionId());
    }

    private void changeTenantPlan(Tenant tenant, Plan plan) {
        if (plan.getId().equals(tenant.getPlanId())) {
            return;
        }
        log.info("Tenant {} plan change: {} → {}", tenant.getId(), tenant.getPlanId(), plan.getName());
        tenant.setPlanId(plan.getId());
        tenantRepository.save(tenant);
    }
}
