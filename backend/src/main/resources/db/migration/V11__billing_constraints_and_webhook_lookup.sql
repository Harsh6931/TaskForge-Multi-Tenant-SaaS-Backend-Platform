-- ─────────────────────────────────────────────────────────────────────────────
-- V11 — Billing constraints + webhook lookup policy (Phase 4)
--
-- No new columns or tables: two unique indexes, one RLS policy, one data backfill.
-- ─────────────────────────────────────────────────────────────────────────────

-- ── One row per Stripe subscription ──────────────────────────────────────────
-- Webhook events for the same Stripe subscription (created → updated → deleted)
-- must update ONE row. The unique index makes a duplicate insert impossible even if
-- two deliveries race. Partial: FREE-plan rows have no Stripe ID.
CREATE UNIQUE INDEX uq_subscriptions_stripe_subscription_id
    ON subscriptions (stripe_subscription_id)
    WHERE stripe_subscription_id IS NOT NULL;

-- ── One usage counter per tenant / metric / billing period ───────────────────
-- Lets UsageGuard count API calls with a single atomic
--   INSERT ... ON CONFLICT (tenant_id, metric, period_start) DO UPDATE
-- instead of read-then-write (which loses increments under concurrency).
CREATE UNIQUE INDEX uq_usage_records_tenant_metric_period
    ON usage_records (tenant_id, metric, period_start);

-- ── Webhooks: find a subscription before the tenant is known ─────────────────
-- Stripe calls /billing/webhook with no JWT, so no tenant is bound and RLS hides
-- every subscription. For events that carry only the Stripe subscription ID
-- (customer.subscription.deleted, invoice.payment_failed) the handler binds
-- app.stripe_subscription_id; this policy exposes exactly that one row. The handler
-- then binds the row's tenant before updating it. Same pattern as api_keys (V10).
CREATE POLICY subscriptions_lookup_by_stripe_id ON subscriptions
    FOR SELECT
    USING (stripe_subscription_id = NULLIF(current_setting('app.stripe_subscription_id', TRUE), ''));

-- ── Every existing tenant starts on FREE ─────────────────────────────────────
-- New tenants are created with the FREE plan by TenantService; this covers rows that
-- existed before Phase 4. (UsageGuard also treats a NULL plan_id as FREE.)
UPDATE tenants
SET plan_id = (SELECT id FROM plans WHERE name = 'FREE')
WHERE plan_id IS NULL;
