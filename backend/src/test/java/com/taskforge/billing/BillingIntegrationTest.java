package com.taskforge.billing;

import com.taskforge.AbstractIntegrationTest;
import com.taskforge.auth.JwtService;
import com.taskforge.auth.util.TokenHashUtil;
import com.taskforge.user.entity.TenantUserRole;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.*;

import static com.taskforge.billing.StripeTestEvents.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Phase 4 end-to-end: real HTTP, real JWTs, real PostgreSQL with RLS on, webhooks signed
 * with real HMAC signatures. Only the outbound call to Stripe (creating a checkout page)
 * is replaced, because it needs a network and a Stripe account.
 *
 * <p>Deliverable under test: "A tenant can hit a plan limit and get blocked; upgrading
 * via Stripe test checkout lifts the limit."
 */
@AutoConfigureMockMvc
@DisplayName("Billing end-to-end — limits, webhooks, checkout, quotas")
class BillingIntegrationTest extends AbstractIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private JwtService jwtService;
    @MockBean  private StripeCheckoutGateway checkoutGateway;

    private UUID tenantId, alice, mia;
    private String adminToken, memberToken;

    @BeforeEach
    void seed() {
        deleteTestPlans();
        tenantId = UUID.randomUUID();
        adminJdbc.update("INSERT INTO tenants (id, name, slug, plan_id) VALUES (?, 'Acme', 'acme', ?)",
                tenantId, planId("FREE"));
        alice = seedUser("alice@acme.test");
        mia   = seedUser("mia@acme.test");
        addMembership(alice, TenantUserRole.ADMIN);
        addMembership(mia, TenantUserRole.MEMBER);
        adminToken  = jwtService.generateAccessToken(alice, tenantId, TenantUserRole.ADMIN);
        memberToken = jwtService.generateAccessToken(mia, tenantId, TenantUserRole.MEMBER);
    }

    @AfterEach
    void removeTestPlans() {
        adminJdbc.update("UPDATE tenants SET plan_id = ? WHERE plan_id IN (SELECT id FROM plans WHERE name LIKE 'TEST_%')",
                planId("FREE"));
        deleteTestPlans();
    }

    // ── The Phase 4 deliverable ─────────────────────────────────────────────

    @Test
    @DisplayName("DELIVERABLE: FREE tenant blocked at 3 projects (402) → Stripe upgrade webhook → 4th project allowed")
    void freeLimitBlocks_upgradeLiftsIt() throws Exception {
        for (int i = 1; i <= 3; i++) {
            createProject("Project " + i).andExpect(status().isCreated());
        }

        createProject("Project 4")
                .andExpect(status().isPaymentRequired())
                .andExpect(jsonPath("$.limit_type").value("projects"))
                .andExpect(jsonPath("$.current").value(3))
                .andExpect(jsonPath("$.maximum").value(3))
                .andExpect(jsonPath("$.upgrade_url").value("/billing/checkout-session"));

        sendWebhook(subscriptionEvent("evt_up", "customer.subscription.created", "sub_1", "active", tenantId, "PRO"))
                .andExpect(status().isOk());

        createProject("Project 4").andExpect(status().isCreated());
        mockMvc.perform(get("/billing/subscription").header("Authorization", bearer(memberToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.plan_name").value("PRO"))
                .andExpect(jsonPath("$.status").value("ACTIVE"));
    }

    @Test
    @DisplayName("Deleting a project frees its slot (soft-deleted projects don't count)")
    void softDeletedProject_freesSlot() throws Exception {
        String first = null;
        for (int i = 1; i <= 3; i++) {
            String body = createProject("P" + i).andExpect(status().isCreated())
                    .andReturn().getResponse().getContentAsString();
            if (first == null) {
                first = body.replaceAll(".*\"id\":\"([^\"]+)\".*", "$1");
            }
        }
        mockMvc.perform(delete("/projects/{id}", first).header("Authorization", bearer(adminToken)))
                .andExpect(status().isNoContent());

        createProject("P4").andExpect(status().isCreated());
    }

    @Test
    @DisplayName("Two simultaneous creates with one slot left → exactly one succeeds (row lock)")
    void concurrentCreates_atLimit_onlyOneWins() throws Exception {
        createProject("P1").andExpect(status().isCreated());
        createProject("P2").andExpect(status().isCreated());

        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<Integer>> results = new ArrayList<>();
        for (int i = 0; i < 2; i++) {
            String name = "Race " + i;
            results.add(pool.submit(() -> {
                go.await();
                return createProject(name).andReturn().getResponse().getStatus();
            }));
        }
        go.countDown();
        List<Integer> statuses = new ArrayList<>();
        for (Future<Integer> f : results) {
            statuses.add(f.get(30, TimeUnit.SECONDS));
        }
        pool.shutdown();

        assertThat(statuses).containsExactlyInAnyOrder(201, 402);
        assertThat(adminJdbc.queryForObject("SELECT count(*) FROM projects WHERE tenant_id = ?",
                Integer.class, tenantId)).isEqualTo(3);
    }

    // ── Webhooks ─────────────────────────────────────────────────────────────

    @Test
    @DisplayName("Webhook replay: an already-processed event changes nothing")
    void replayedEvent_isIgnored() throws Exception {
        String created = subscriptionEvent("evt_a", "customer.subscription.created", "sub_1", "active", tenantId, "PRO");
        sendWebhook(created).andExpect(status().isOk());
        sendWebhook(subscriptionEvent("evt_b", "customer.subscription.updated", "sub_1", "past_due", tenantId, "PRO"))
                .andExpect(status().isOk());

        // Stripe re-delivers the OLD "active" event — it must not undo the later past_due.
        sendWebhook(created).andExpect(status().isOk());

        assertThat(subscriptionStatus("sub_1")).isEqualTo("PAST_DUE");
        assertThat(adminJdbc.queryForObject("SELECT count(*) FROM subscriptions", Integer.class)).isEqualTo(1);
        assertThat(adminJdbc.queryForObject("SELECT count(*) FROM processed_stripe_events", Integer.class)).isEqualTo(2);
    }

    @Test
    @DisplayName("Webhook with a forged signature → 400, no state change, event not recorded")
    void forgedWebhook_rejected() throws Exception {
        String payload = subscriptionEvent("evt_f", "customer.subscription.created", "sub_f", "active", tenantId, "ENTERPRISE");

        mockMvc.perform(post("/billing/webhook")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("Stripe-Signature", sign(payload, "whsec_attacker", System.currentTimeMillis() / 1000))
                        .content(payload))
                .andExpect(status().isBadRequest());

        assertThat(tenantPlan()).isEqualTo("FREE");
        assertThat(adminJdbc.queryForObject("SELECT count(*) FROM processed_stripe_events", Integer.class)).isZero();
    }

    @Test
    @DisplayName("Cancellation webhook → tenant back on FREE and over-limit creation blocked again")
    void cancellation_downgradesToFree() throws Exception {
        sendWebhook(subscriptionEvent("evt_1", "customer.subscription.created", "sub_1", "active", tenantId, "PRO"))
                .andExpect(status().isOk());
        for (int i = 1; i <= 4; i++) {
            createProject("P" + i).andExpect(status().isCreated());
        }

        sendWebhook(subscriptionEvent("evt_2", "customer.subscription.deleted", "sub_1", "canceled", tenantId, "PRO"))
                .andExpect(status().isOk());

        assertThat(tenantPlan()).isEqualTo("FREE");
        assertThat(subscriptionStatus("sub_1")).isEqualTo("CANCELLED");
        createProject("P5").andExpect(status().isPaymentRequired());
    }

    @Test
    @DisplayName("Payment failed → PAST_DUE but the paid plan is kept while Stripe retries")
    void paymentFailed_keepsPlan() throws Exception {
        sendWebhook(subscriptionEvent("evt_1", "customer.subscription.created", "sub_1", "active", tenantId, "PRO"))
                .andExpect(status().isOk());

        sendWebhook(paymentFailedEvent("evt_2", "sub_1")).andExpect(status().isOk());

        assertThat(subscriptionStatus("sub_1")).isEqualTo("PAST_DUE");
        assertThat(tenantPlan()).isEqualTo("PRO");
    }

    // ── Plans & checkout ─────────────────────────────────────────────────────

    @Test
    @DisplayName("GET /billing/plans is public and cheapest-first")
    void plans_publicAndSorted() throws Exception {
        mockMvc.perform(get("/billing/plans"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(3)))
                .andExpect(jsonPath("$[0].name").value("FREE"))
                .andExpect(jsonPath("$[1].name").value("PRO"))
                .andExpect(jsonPath("$[2].name").value("ENTERPRISE"));
    }

    @Test
    @DisplayName("Checkout: ADMIN gets a Stripe URL; MEMBER 403; FREE plan 409; already paying 409")
    void checkoutSession_rules() throws Exception {
        when(checkoutGateway.createSubscriptionCheckout(eq("PRO"), eq(1999), eq(tenantId)))
                .thenReturn("https://checkout.stripe.test/c/pay_123");

        checkout(adminToken, planId("PRO"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.checkout_url").value("https://checkout.stripe.test/c/pay_123"));
        checkout(memberToken, planId("PRO")).andExpect(status().isForbidden());
        checkout(adminToken, planId("FREE")).andExpect(status().isConflict());

        // Nothing changed yet — the upgrade waits for Stripe's webhook.
        assertThat(tenantPlan()).isEqualTo("FREE");

        sendWebhook(subscriptionEvent("evt_1", "customer.subscription.created", "sub_1", "active", tenantId, "PRO"))
                .andExpect(status().isOk());
        checkout(adminToken, planId("ENTERPRISE")).andExpect(status().isConflict());
    }

    // ── API-call quota & seats ───────────────────────────────────────────────

    @Test
    @DisplayName("API-key calls are metered per month: 3rd call on a 2-call plan → 402; web (JWT) calls are not")
    void apiKeyCalls_metered() throws Exception {
        usePlan(customPlan("TEST_API", 5, 3, 2));
        String rawKey = "tf_" + UUID.randomUUID().toString().replace("-", "");
        adminJdbc.update("INSERT INTO api_keys (tenant_id, key_hash, name) VALUES (?, ?, 'ci')",
                tenantId, TokenHashUtil.sha256(rawKey));

        for (int i = 0; i < 2; i++) {
            mockMvc.perform(get("/projects").header("Authorization", "ApiKey " + rawKey)).andExpect(status().isOk());
        }
        mockMvc.perform(get("/projects").header("Authorization", "ApiKey " + rawKey))
                .andExpect(status().isPaymentRequired())
                .andExpect(jsonPath("$.limit_type").value("api_calls"));

        mockMvc.perform(get("/projects").header("Authorization", bearer(adminToken))).andExpect(status().isOk());
        assertThat(adminJdbc.queryForObject(
                "SELECT value FROM usage_records WHERE tenant_id = ? AND metric = 'API_CALLS'",
                Integer.class, tenantId)).isEqualTo(2);
    }

    @Test
    @DisplayName("Seats: adding a member on a full 2-seat plan → 402; with room → 201")
    void seatLimit_enforced() throws Exception {
        seedUser("bob@else.test");
        usePlan(customPlan("TEST_SEATS", 2, 3, 100));
        addMember(adminToken, "bob@else.test", "MEMBER")
                .andExpect(status().isPaymentRequired())
                .andExpect(jsonPath("$.limit_type").value("seats"));

        usePlan(planId("FREE")); // 5 seats
        addMember(adminToken, "bob@else.test", "MEMBER").andExpect(status().isCreated());
        addMember(adminToken, "bob@else.test", "MEMBER").andExpect(status().isConflict());
    }

    @Test
    @DisplayName("Members: a MANAGER cannot hand out ADMIN; a MEMBER cannot add anyone")
    void addMember_roleRules() throws Exception {
        UUID manager = seedUser("max@acme.test");
        addMembership(manager, TenantUserRole.MANAGER);
        seedUser("bob@else.test");
        String managerToken = jwtService.generateAccessToken(manager, tenantId, TenantUserRole.MANAGER);

        addMember(managerToken, "bob@else.test", "ADMIN").andExpect(status().isForbidden());
        addMember(memberToken, "bob@else.test", "VIEWER").andExpect(status().isForbidden());
        addMember(managerToken, "bob@else.test", "VIEWER").andExpect(status().isCreated());
    }

    // ── Workspace creation ───────────────────────────────────────────────────

    @Test
    @DisplayName("A brand-new user creates a workspace: FREE plan, ADMIN membership, can switch into it")
    void newUser_createsWorkspace() throws Exception {
        UUID newUser = seedUser("nina@new.test");
        String tenantless = jwtService.generateAccessToken(newUser, null, null);

        String body = mockMvc.perform(post("/tenants").header("Authorization", bearer(tenantless))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Nina Labs\",\"slug\":\"nina-labs\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.role").value("ADMIN"))
                .andReturn().getResponse().getContentAsString();
        UUID newTenant = UUID.fromString(body.replaceAll(".*\"tenant_id\":\"([^\"]+)\".*", "$1"));

        assertThat(adminJdbc.queryForObject(
                "SELECT p.name FROM tenants t JOIN plans p ON p.id = t.plan_id WHERE t.id = ?",
                String.class, newTenant)).isEqualTo("FREE");
        mockMvc.perform(post("/auth/switch-tenant/{id}", newTenant).header("Authorization", bearer(tenantless)))
                .andExpect(status().isOk());

        mockMvc.perform(post("/tenants").header("Authorization", bearer(tenantless))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Copycat\",\"slug\":\"nina-labs\"}"))
                .andExpect(status().isConflict());
    }

    // ── Helpers ──────────────────────────────────────────────────────────────

    private ResultActions createProject(String name) throws Exception {
        return mockMvc.perform(post("/projects").header("Authorization", bearer(adminToken))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"" + name + "\"}"));
    }

    private ResultActions sendWebhook(String payload) throws Exception {
        return mockMvc.perform(post("/billing/webhook")
                .contentType(MediaType.APPLICATION_JSON)
                .header("Stripe-Signature", sign(payload))
                .content(payload));
    }

    private ResultActions checkout(String token, UUID planId) throws Exception {
        return mockMvc.perform(post("/billing/checkout-session").header("Authorization", bearer(token))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"plan_id\":\"" + planId + "\"}"));
    }

    private ResultActions addMember(String token, String email, String role) throws Exception {
        return mockMvc.perform(post("/tenants/members").header("Authorization", bearer(token))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"" + email + "\",\"role\":\"" + role + "\"}"));
    }

    private static String bearer(String token) {
        return "Bearer " + token;
    }

    private UUID seedUser(String email) {
        UUID id = UUID.randomUUID();
        adminJdbc.update("INSERT INTO users (id, email, password_hash, full_name) VALUES (?, ?, 'x', 'Test User')",
                id, email);
        return id;
    }

    private void addMembership(UUID userId, TenantUserRole role) {
        adminJdbc.update("INSERT INTO tenant_users (tenant_id, user_id, role) VALUES (?, ?, ?::tenant_user_role)",
                tenantId, userId, role.name());
    }

    private UUID planId(String name) {
        return adminJdbc.queryForObject("SELECT id FROM plans WHERE name = ?", UUID.class, name);
    }

    private UUID customPlan(String name, int seats, int projects, int apiCalls) {
        UUID id = UUID.randomUUID();
        adminJdbc.update("INSERT INTO plans (id, name, max_seats, max_projects, max_storage_mb, "
                + "max_api_calls_month, price_cents) VALUES (?, ?, ?, ?, 100, ?, 0)", id, name, seats, projects, apiCalls);
        return id;
    }

    private void usePlan(UUID planId) {
        adminJdbc.update("UPDATE tenants SET plan_id = ? WHERE id = ?", planId, tenantId);
    }

    private void deleteTestPlans() {
        adminJdbc.update("DELETE FROM plans WHERE name LIKE 'TEST_%' "
                + "AND id NOT IN (SELECT plan_id FROM tenants WHERE plan_id IS NOT NULL)");
    }

    private String tenantPlan() {
        return adminJdbc.queryForObject(
                "SELECT p.name FROM tenants t JOIN plans p ON p.id = t.plan_id WHERE t.id = ?", String.class, tenantId);
    }

    private String subscriptionStatus(String stripeId) {
        return adminJdbc.queryForObject(
                "SELECT status::text FROM subscriptions WHERE stripe_subscription_id = ?", String.class, stripeId);
    }
}
