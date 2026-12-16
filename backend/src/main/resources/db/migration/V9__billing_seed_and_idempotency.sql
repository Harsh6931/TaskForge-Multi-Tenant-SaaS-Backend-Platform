-- ─────────────────────────────────────────────────────────────────────────────
-- V9 — Billing seed data + webhook idempotency table
--
-- Context:
--   V3 already created: plans, subscriptions, usage_records (schema only, no data).
--   V7 already applied RLS on subscriptions and usage_records.
--
--   This migration adds:
--     1. processed_stripe_events  — idempotency log for Stripe webhook events.
--        Ensures each Stripe event is processed exactly once, even on retries.
--     2. Plan seed rows            — the three tiers TaskForge offers.
--        Plans are template data, not user-created records. Seeded here so
--        UsageGuard can enforce limits immediately on first signup.
--
-- Why a separate table for event idempotency instead of checking subscriptions?
--   Stripe sends the same event multiple times on network failures (at-least-once
--   delivery). The subscriptions table records billing STATE, not event HISTORY.
--   A dedicated event log with the Stripe event ID as the PK gives an atomic
--   duplicate-prevention mechanism via a PK violation — no race conditions possible.
-- ─────────────────────────────────────────────────────────────────────────────

-- ── processed_stripe_events ──────────────────────────────────────────────────
-- Stores Stripe event IDs that have already been handled.
-- Webhook handler does an INSERT here BEFORE processing; on duplicate PK
-- (DataIntegrityViolationException in Spring), it skips reprocessing.
-- This is the optimistic-insert idempotency pattern.
CREATE TABLE IF NOT EXISTS processed_stripe_events (
    event_id     VARCHAR(255) PRIMARY KEY,  -- Stripe event ID, e.g. "evt_1AbcXyz..."
    processed_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

-- ── Add UNIQUE constraint on plans.name ───────────────────────────────────────
-- V3 created plans.name as VARCHAR(100) NOT NULL but without a UNIQUE constraint.
-- ON CONFLICT (name) requires a unique index. Adding it here rather than
-- modifying V3, which has already run in existing environments.
ALTER TABLE plans ADD CONSTRAINT uq_plans_name UNIQUE (name);

-- ── Plan seed data ────────────────────────────────────────────────────────────
-- Three tiers decided in AGENTS.md Phase 4 planning.
-- Limits chosen to reflect realistic SaaS progression:
--   FREE       → Evaluate the product (small team, few projects, low API quota)
--   PRO        → Growing team (20 seats, full usage, $19.99/month)
--   ENTERPRISE → Large org with high volume ($99.99/month flat, generous limits)
--
-- price_cents is in USD cents (0 = free, 1999 = $19.99, 9999 = $99.99).
-- INSERT ... ON CONFLICT DO NOTHING makes this migration idempotent —
-- safe to rerun in test environments that don't fully reset between runs.
INSERT INTO plans (name, max_seats, max_projects, max_storage_mb, max_api_calls_month, price_cents)
VALUES
    ('FREE',       5,    3,    512,    1000,   0    ),
    ('PRO',        20,   20,   5120,   50000,  1999 ),
    ('ENTERPRISE', 100,  100,  51200,  500000, 9999 )
ON CONFLICT (name) DO NOTHING;

