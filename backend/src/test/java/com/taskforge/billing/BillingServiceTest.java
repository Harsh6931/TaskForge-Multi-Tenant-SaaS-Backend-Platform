package com.taskforge.billing;

import com.taskforge.billing.dto.PlanResponse;
import com.taskforge.billing.dto.SubscriptionResponse;
import com.taskforge.billing.entity.Plan;
import com.taskforge.billing.entity.Subscription;
import com.taskforge.billing.entity.SubscriptionStatus;
import com.taskforge.billing.repository.PlanRepository;
import com.taskforge.billing.repository.SubscriptionRepository;
import com.taskforge.tenant.entity.Tenant;
import com.taskforge.tenant.repository.TenantRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@DisplayName("BillingService — subscription state transitions")
class BillingServiceTest {

    @Mock PlanRepository         planRepository;
    @Mock SubscriptionRepository subscriptionRepository;
    @Mock TenantRepository       tenantRepository;
    @InjectMocks BillingService  billingService;

    private final Instant start = Instant.parse("2026-01-01T00:00:00Z");
    private final Instant end   = Instant.parse("2026-02-01T00:00:00Z");

    private Plan free, pro;
    private Tenant tenant;
    private UUID tenantId;

    @BeforeEach
    void setUp() {
        free = Plan.builder().id(UUID.randomUUID()).name("FREE").priceCents(0).build();
        pro  = Plan.builder().id(UUID.randomUUID()).name("PRO").priceCents(1999).build();
        tenantId = UUID.randomUUID();
        tenant = new Tenant();
        tenant.setId(tenantId);
        tenant.setPlanId(free.getId());
    }

    private StripeSubscriptionUpdate update(SubscriptionStatus status) {
        return new StripeSubscriptionUpdate("sub_1", tenantId, "PRO", status, start, end);
    }

    private void knownPlanAndTenant() {
        when(planRepository.findByName("PRO")).thenReturn(Optional.of(pro));
        when(tenantRepository.findById(tenantId)).thenReturn(Optional.of(tenant));
    }

    @Test
    @DisplayName("planFor: tenant with no plan → FREE")
    void planFor_nullPlan_isFree() {
        tenant.setPlanId(null);
        when(planRepository.findByName("FREE")).thenReturn(Optional.of(free));

        assertThat(billingService.planFor(tenant)).isSameAs(free);
    }

    @Test
    @DisplayName("listPlans: cheapest first")
    void listPlans_sortedByPrice() {
        when(planRepository.findAll()).thenReturn(List.of(pro, free));

        assertThat(billingService.listPlans()).extracting(PlanResponse::name).containsExactly("FREE", "PRO");
    }

    @Test
    @DisplayName("ACTIVE event for a new subscription → row created with dates, tenant upgraded to PRO")
    void apply_active_createsSubscriptionAndUpgrades() {
        knownPlanAndTenant();
        when(subscriptionRepository.findByStripeSubscriptionId("sub_1")).thenReturn(Optional.empty());

        billingService.applyStripeSubscription(update(SubscriptionStatus.ACTIVE));

        ArgumentCaptor<Subscription> saved = ArgumentCaptor.forClass(Subscription.class);
        verify(subscriptionRepository).save(saved.capture());
        assertThat(saved.getValue().getStripeSubscriptionId()).isEqualTo("sub_1");
        assertThat(saved.getValue().getPlan()).isSameAs(pro);
        assertThat(saved.getValue().getStatus()).isEqualTo(SubscriptionStatus.ACTIVE);
        assertThat(saved.getValue().getCurrentPeriodStart()).isEqualTo(start);
        assertThat(saved.getValue().getCurrentPeriodEnd()).isEqualTo(end);
        assertThat(tenant.getPlanId()).isEqualTo(pro.getId());
    }

    @Test
    @DisplayName("PAST_DUE event (e.g. first payment incomplete) → recorded, tenant plan unchanged")
    void apply_pastDue_doesNotChangePlan() {
        knownPlanAndTenant();
        when(subscriptionRepository.findByStripeSubscriptionId("sub_1")).thenReturn(Optional.empty());

        billingService.applyStripeSubscription(update(SubscriptionStatus.PAST_DUE));

        verify(subscriptionRepository).save(any());
        assertThat(tenant.getPlanId()).isEqualTo(free.getId());
        verify(tenantRepository, never()).save(any());
    }

    @Test
    @DisplayName("Event for an already-cancelled subscription → ignored (cancelled is terminal in Stripe)")
    void apply_afterCancellation_isIgnored() {
        knownPlanAndTenant();
        Subscription cancelled = Subscription.builder().stripeSubscriptionId("sub_1")
                .status(SubscriptionStatus.CANCELLED).plan(pro).build();
        when(subscriptionRepository.findByStripeSubscriptionId("sub_1")).thenReturn(Optional.of(cancelled));

        billingService.applyStripeSubscription(update(SubscriptionStatus.ACTIVE));

        assertThat(cancelled.getStatus()).isEqualTo(SubscriptionStatus.CANCELLED);
        verify(subscriptionRepository, never()).save(any());
        assertThat(tenant.getPlanId()).isEqualTo(free.getId());
    }

    @Test
    @DisplayName("cancel → status CANCELLED and tenant back on FREE")
    void cancel_downgradesToFree() {
        tenant.setPlanId(pro.getId());
        Subscription sub = Subscription.builder().tenantId(tenantId).plan(pro)
                .stripeSubscriptionId("sub_1").status(SubscriptionStatus.ACTIVE).build();
        when(tenantRepository.findById(tenantId)).thenReturn(Optional.of(tenant));
        when(planRepository.findByName("FREE")).thenReturn(Optional.of(free));

        billingService.cancel(sub);

        assertThat(sub.getStatus()).isEqualTo(SubscriptionStatus.CANCELLED);
        assertThat(tenant.getPlanId()).isEqualTo(free.getId());
    }

    @Test
    @DisplayName("markPastDue on ACTIVE → PAST_DUE, plan untouched (Stripe is still retrying)")
    void markPastDue_keepsPlan() {
        tenant.setPlanId(pro.getId());
        Subscription sub = Subscription.builder().tenantId(tenantId).plan(pro)
                .stripeSubscriptionId("sub_1").status(SubscriptionStatus.ACTIVE).build();

        billingService.markPastDue(sub);

        assertThat(sub.getStatus()).isEqualTo(SubscriptionStatus.PAST_DUE);
        assertThat(tenant.getPlanId()).isEqualTo(pro.getId());
        verifyNoInteractions(tenantRepository);
    }

    @Test
    @DisplayName("markPastDue on CANCELLED → no change")
    void markPastDue_onCancelled_noChange() {
        Subscription sub = Subscription.builder().status(SubscriptionStatus.CANCELLED).build();

        billingService.markPastDue(sub);

        assertThat(sub.getStatus()).isEqualTo(SubscriptionStatus.CANCELLED);
        verify(subscriptionRepository, never()).save(any());
    }

    @Test
    @DisplayName("currentSubscription: no Stripe subscription → FREE, ACTIVE, no id or dates")
    void currentSubscription_freeTenant() {
        when(tenantRepository.findById(tenantId)).thenReturn(Optional.of(tenant));
        when(planRepository.findById(free.getId())).thenReturn(Optional.of(free));
        when(subscriptionRepository.findFirstByTenantIdAndStatusNotOrderByCurrentPeriodEndDesc(
                tenantId, SubscriptionStatus.CANCELLED)).thenReturn(Optional.empty());

        SubscriptionResponse response = billingService.currentSubscription(tenantId);

        assertThat(response.planName()).isEqualTo("FREE");
        assertThat(response.status()).isEqualTo("ACTIVE");
        assertThat(response.subscriptionId()).isNull();
    }
}
