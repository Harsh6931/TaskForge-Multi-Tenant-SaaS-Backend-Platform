package com.taskforge.billing;

import com.taskforge.billing.entity.Plan;
import com.taskforge.billing.repository.PlanRepository;
import com.taskforge.common.exception.InvalidCheckoutRequestException;
import com.taskforge.common.exception.ResourceNotFoundException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

/**
 * Decides whether a tenant may start a checkout, then asks Stripe for the payment page.
 *
 * <p>Nothing changes in our database here. The upgrade only happens when Stripe confirms
 * payment via webhook — a user who opens checkout and walks away stays on their plan.
 */
@Service
@RequiredArgsConstructor
public class StripeCheckoutService {

    private final PlanRepository        planRepository;
    private final BillingService        billingService;
    private final StripeCheckoutGateway gateway;

    @Transactional(readOnly = true)
    public String createCheckoutSession(UUID planId, UUID tenantId) {
        Plan plan = planRepository.findById(planId)
                .orElseThrow(() -> new ResourceNotFoundException("Plan", planId));

        if (plan.getPriceCents() <= 0) {
            throw new InvalidCheckoutRequestException(
                    "The " + plan.getName() + " plan is free — no checkout is needed.");
        }
        // A second checkout would create a second Stripe subscription and bill twice.
        // Changing an existing paid plan belongs in Stripe's customer portal (not built yet).
        if (billingService.hasLivePaidSubscription(tenantId)) {
            throw new InvalidCheckoutRequestException(
                    "This workspace already has a paid subscription. Cancel it before starting a new checkout.");
        }

        return gateway.createSubscriptionCheckout(plan.getName(), plan.getPriceCents(), tenantId);
    }
}
