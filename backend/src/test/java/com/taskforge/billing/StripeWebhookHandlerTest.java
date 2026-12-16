package com.taskforge.billing;

import com.taskforge.billing.entity.Subscription;
import com.taskforge.billing.entity.SubscriptionStatus;
import com.taskforge.billing.repository.SubscriptionRepository;
import com.taskforge.common.exception.InvalidStripeSignatureException;
import com.taskforge.config.StripeProperties;
import com.taskforge.tenant.DbSessionContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import static com.taskforge.billing.StripeTestEvents.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@DisplayName("StripeWebhookHandler — authenticity, exactly-once, routing")
class StripeWebhookHandlerTest {

    @Mock BillingService         billingService;
    @Mock SubscriptionRepository subscriptionRepository;
    @Mock DbSessionContext       dbSessionContext;
    @Mock JdbcTemplate           jdbcTemplate;

    private StripeWebhookHandler handler;
    private final UUID tenantId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        StripeProperties props = new StripeProperties();
        props.setWebhookSecret(SECRET);
        handler = new StripeWebhookHandler(props, billingService, subscriptionRepository,
                dbSessionContext, jdbcTemplate, Clock.systemUTC());
    }

    private void firstDelivery(String eventId) {
        when(jdbcTemplate.update(StripeWebhookHandler.MARK_PROCESSED_SQL, eventId)).thenReturn(1);
    }

    // ── Authenticity ─────────────────────────────────────────────────────────

    @Test
    @DisplayName("Signed with the wrong secret → rejected before anything is recorded")
    void wrongSecret_rejected() {
        String payload = subscriptionEvent("evt_1", "customer.subscription.created", "sub_1", "active", tenantId, "PRO");
        String forged = sign(payload, "whsec_attacker", Instant.now().getEpochSecond());

        assertThatThrownBy(() -> handler.handle(payload, forged)).isInstanceOf(InvalidStripeSignatureException.class);
        verifyNoInteractions(jdbcTemplate, billingService);
    }

    @Test
    @DisplayName("Body altered after signing → rejected")
    void tamperedBody_rejected() {
        String payload = subscriptionEvent("evt_1", "customer.subscription.created", "sub_1", "active", tenantId, "PRO");
        String signature = sign(payload);
        String tampered = payload.replace("\"PRO\"", "\"ENTERPRISE\"");

        assertThatThrownBy(() -> handler.handle(tampered, signature)).isInstanceOf(InvalidStripeSignatureException.class);
    }

    @Test
    @DisplayName("Valid signature but 10 minutes old (replayed capture) → rejected")
    void staleSignature_rejected() {
        String payload = subscriptionEvent("evt_1", "customer.subscription.created", "sub_1", "active", tenantId, "PRO");
        String old = sign(payload, SECRET, Instant.now().minusSeconds(600).getEpochSecond());

        assertThatThrownBy(() -> handler.handle(payload, old)).isInstanceOf(InvalidStripeSignatureException.class);
    }

    @Test
    @DisplayName("No Stripe-Signature header → rejected")
    void missingHeader_rejected() {
        assertThatThrownBy(() -> handler.handle("{}", null)).isInstanceOf(InvalidStripeSignatureException.class);
    }

    // ── Exactly-once ─────────────────────────────────────────────────────────

    @Test
    @DisplayName("Duplicate delivery (event ID already recorded) → billing state never touched")
    void duplicateEvent_skipped() {
        String payload = subscriptionEvent("evt_dup", "customer.subscription.created", "sub_1", "active", tenantId, "PRO");
        when(jdbcTemplate.update(StripeWebhookHandler.MARK_PROCESSED_SQL, "evt_dup")).thenReturn(0);

        handler.handle(payload, sign(payload));

        verifyNoInteractions(billingService, dbSessionContext);
    }

    // ── Routing ──────────────────────────────────────────────────────────────

    @Test
    @DisplayName("subscription.created (active) → tenant bound, update passed with mapped status and dates")
    void subscriptionCreated_appliesUpdate() {
        String payload = subscriptionEvent("evt_1", "customer.subscription.created", "sub_1", "active", tenantId, "PRO");
        firstDelivery("evt_1");

        handler.handle(payload, sign(payload));

        verify(dbSessionContext).bindTenant(tenantId);
        verify(billingService).applyStripeSubscription(new StripeSubscriptionUpdate("sub_1", tenantId, "PRO",
                SubscriptionStatus.ACTIVE, Instant.ofEpochSecond(PERIOD_START), Instant.ofEpochSecond(PERIOD_END)));
    }

    @Test
    @DisplayName("Subscription without our metadata → ignored")
    void subscriptionWithoutMetadata_ignored() {
        String payload = subscriptionEvent("evt_2", "customer.subscription.updated", "sub_x", "active", null, null);
        firstDelivery("evt_2");

        handler.handle(payload, sign(payload));

        verifyNoInteractions(billingService);
    }

    @Test
    @DisplayName("subscription.deleted → looked up by Stripe ID, its tenant bound, cancelled")
    void subscriptionDeleted_cancels() {
        String payload = subscriptionEvent("evt_3", "customer.subscription.deleted", "sub_1", "canceled", tenantId, "PRO");
        firstDelivery("evt_3");
        Subscription sub = Subscription.builder().stripeSubscriptionId("sub_1").tenantId(tenantId).build();
        when(subscriptionRepository.findByStripeSubscriptionId("sub_1")).thenReturn(Optional.of(sub));

        handler.handle(payload, sign(payload));

        verify(dbSessionContext).bindStripeSubscriptionId("sub_1");
        verify(dbSessionContext).bindTenant(tenantId);
        verify(billingService).cancel(sub);
    }

    @Test
    @DisplayName("invoice.payment_failed → subscription marked past due")
    void paymentFailed_marksPastDue() {
        String payload = paymentFailedEvent("evt_4", "sub_1");
        firstDelivery("evt_4");
        Subscription sub = Subscription.builder().stripeSubscriptionId("sub_1").tenantId(tenantId).build();
        when(subscriptionRepository.findByStripeSubscriptionId("sub_1")).thenReturn(Optional.of(sub));

        handler.handle(payload, sign(payload));

        verify(billingService).markPastDue(sub);
    }

    @Test
    @DisplayName("Unrelated event type → recorded, nothing else")
    void unknownType_ignored() {
        String payload = subscriptionEvent("evt_5", "customer.created", "sub_1", "active", tenantId, "PRO");
        firstDelivery("evt_5");

        handler.handle(payload, sign(payload));

        verifyNoInteractions(billingService);
    }

    @Test
    @DisplayName("Stripe status mapping: only active/trialing grant the plan")
    void statusMapping() {
        assertThat(StripeWebhookHandler.mapStatus("active")).isEqualTo(SubscriptionStatus.ACTIVE);
        assertThat(StripeWebhookHandler.mapStatus("trialing")).isEqualTo(SubscriptionStatus.ACTIVE);
        assertThat(StripeWebhookHandler.mapStatus("canceled")).isEqualTo(SubscriptionStatus.CANCELLED);
        assertThat(StripeWebhookHandler.mapStatus("incomplete_expired")).isEqualTo(SubscriptionStatus.CANCELLED);
        assertThat(StripeWebhookHandler.mapStatus("incomplete")).isEqualTo(SubscriptionStatus.PAST_DUE);
        assertThat(StripeWebhookHandler.mapStatus("past_due")).isEqualTo(SubscriptionStatus.PAST_DUE);
        assertThat(StripeWebhookHandler.mapStatus("unpaid")).isEqualTo(SubscriptionStatus.PAST_DUE);
    }
}
