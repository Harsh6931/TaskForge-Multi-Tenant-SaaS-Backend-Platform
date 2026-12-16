package com.taskforge.billing;

import com.taskforge.billing.entity.Plan;
import com.taskforge.billing.repository.PlanRepository;
import com.taskforge.common.exception.InvalidCheckoutRequestException;
import com.taskforge.common.exception.ResourceNotFoundException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@DisplayName("StripeCheckoutService — who may start a checkout")
class StripeCheckoutServiceTest {

    @Mock PlanRepository        planRepository;
    @Mock BillingService        billingService;
    @Mock StripeCheckoutGateway gateway;
    @InjectMocks StripeCheckoutService service;

    private final UUID tenantId = UUID.randomUUID();
    private final Plan pro  = Plan.builder().id(UUID.randomUUID()).name("PRO").priceCents(1999).build();
    private final Plan free = Plan.builder().id(UUID.randomUUID()).name("FREE").priceCents(0).build();

    @Test
    @DisplayName("PRO for a FREE tenant → Stripe checkout created with plan, price and tenant")
    void paidPlan_createsCheckout() {
        when(planRepository.findById(pro.getId())).thenReturn(Optional.of(pro));
        when(gateway.createSubscriptionCheckout("PRO", 1999, tenantId)).thenReturn("https://checkout.stripe.test/s1");

        assertThat(service.createCheckoutSession(pro.getId(), tenantId)).isEqualTo("https://checkout.stripe.test/s1");
    }

    @Test
    @DisplayName("FREE plan → 409, Stripe never called")
    void freePlan_refused() {
        when(planRepository.findById(free.getId())).thenReturn(Optional.of(free));

        assertThatThrownBy(() -> service.createCheckoutSession(free.getId(), tenantId))
                .isInstanceOf(InvalidCheckoutRequestException.class);
        verifyNoInteractions(gateway);
    }

    @Test
    @DisplayName("Tenant already paying → 409 (a second checkout would bill twice)")
    void alreadySubscribed_refused() {
        when(planRepository.findById(pro.getId())).thenReturn(Optional.of(pro));
        when(billingService.hasLivePaidSubscription(tenantId)).thenReturn(true);

        assertThatThrownBy(() -> service.createCheckoutSession(pro.getId(), tenantId))
                .isInstanceOf(InvalidCheckoutRequestException.class);
        verifyNoInteractions(gateway);
    }

    @Test
    @DisplayName("Unknown plan → 404")
    void unknownPlan_404() {
        UUID missing = UUID.randomUUID();
        when(planRepository.findById(missing)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.createCheckoutSession(missing, tenantId))
                .isInstanceOf(ResourceNotFoundException.class);
    }
}
