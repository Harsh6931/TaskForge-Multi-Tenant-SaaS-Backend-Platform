package com.taskforge.billing;

import com.taskforge.billing.dto.CheckoutSessionResponse;
import com.taskforge.billing.dto.CreateCheckoutSessionRequest;
import com.taskforge.billing.dto.PlanResponse;
import com.taskforge.billing.dto.SubscriptionResponse;
import com.taskforge.tenant.TenantContextHolder;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * Billing endpoints.
 *
 * <ul>
 *   <li>{@code GET  /billing/plans}            — public pricing page data</li>
 *   <li>{@code GET  /billing/subscription}     — current plan/status of the caller's workspace</li>
 *   <li>{@code POST /billing/checkout-session} — ADMIN only (RBAC: "Manage billing")</li>
 *   <li>{@code POST /billing/webhook}          — public, called by Stripe; trusted only via
 *       its signature header</li>
 * </ul>
 */
@RestController
@RequestMapping("/billing")
@RequiredArgsConstructor
public class BillingController {

    private final BillingService        billingService;
    private final StripeCheckoutService checkoutService;
    private final StripeWebhookHandler  webhookHandler;

    @GetMapping("/plans")
    public List<PlanResponse> listPlans() {
        return billingService.listPlans();
    }

    @GetMapping("/subscription")
    @PreAuthorize("hasAnyRole('ADMIN', 'MANAGER', 'MEMBER', 'VIEWER')")
    public SubscriptionResponse currentSubscription() {
        return billingService.currentSubscription(TenantContextHolder.getTenantId());
    }

    @PostMapping("/checkout-session")
    @PreAuthorize("hasRole('ADMIN')")
    public CheckoutSessionResponse createCheckoutSession(@Valid @RequestBody CreateCheckoutSessionRequest request) {
        String url = checkoutService.createCheckoutSession(request.planId(), TenantContextHolder.getTenantId());
        return new CheckoutSessionResponse(url);
    }

    /**
     * The body is taken as a raw String on purpose: the signature is computed over the
     * exact bytes Stripe sent. Parsing to JSON and re-serialising would change them
     * (spacing, key order) and every signature check would fail.
     */
    @PostMapping("/webhook")
    public ResponseEntity<Void> stripeWebhook(
            @RequestBody String payload,
            @RequestHeader(value = "Stripe-Signature", required = false) String signature) {
        webhookHandler.handle(payload, signature);
        return ResponseEntity.ok().build();
    }
}
