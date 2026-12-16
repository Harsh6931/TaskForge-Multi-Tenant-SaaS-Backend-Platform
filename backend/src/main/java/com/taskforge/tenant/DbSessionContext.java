package com.taskforge.tenant;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.UUID;

/**
 * DbSessionContext — binds an RLS session variable in the MIDDLE of a transaction.
 *
 * <p>{@link TenantAwareJpaTransactionManager} covers the normal case: the tenant and user
 * are known from the token before the transaction starts. A few flows only learn the
 * identity from the database itself, inside the transaction:
 * <ul>
 *   <li>login / refresh — the user is found by email or refresh token, then their
 *       memberships are read (policy {@code tenant_users_self_select})</li>
 *   <li>API-key authentication — the key row is found by hash
 *       (policy {@code api_keys_lookup_by_hash}), which reveals the tenant</li>
 *   <li>Stripe webhooks — the subscription is found by its Stripe ID
 *       (policy {@code subscriptions_lookup_by_stripe_id}), which reveals the tenant</li>
 *   <li>Tenant creation — the new tenant must be bound before its first membership row
 *       can be inserted</li>
 * </ul>
 *
 * <p>Values are transaction-local ({@code set_config(..., true)}) and passed as bind
 * parameters. JdbcTemplate runs on the same connection as JPA because JpaTransactionManager
 * exposes its JDBC connection to the DataSource for the transaction's duration.
 */
@Component
@RequiredArgsConstructor
public class DbSessionContext {

    private static final String SET_CONFIG_SQL = "SELECT set_config(?, ?, true)";

    private final JdbcTemplate jdbcTemplate;

    public void bindUser(UUID userId) {
        set("app.current_user_id", userId.toString());
    }

    public void bindTenant(UUID tenantId) {
        set("app.current_tenant_id", tenantId.toString());
    }

    public void bindApiKeyHash(String keyHash) {
        set("app.api_key_hash", keyHash);
    }

    /** Stripe webhooks: lets RLS policy subscriptions_lookup_by_stripe_id expose that row. */
    public void bindStripeSubscriptionId(String stripeSubscriptionId) {
        set("app.stripe_subscription_id", stripeSubscriptionId);
    }

    private void set(String name, String value) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            // Outside a transaction the setting would apply to a random pooled
            // connection and be gone before the next query — fail loudly instead.
            throw new IllegalStateException(
                    "DbSessionContext must be used inside a @Transactional method (setting " + name + ")");
        }
        jdbcTemplate.queryForObject(SET_CONFIG_SQL, String.class, name, value);
    }
}
