-- ─────────────────────────────────────────────────────────────────────────────
-- V10 — Least-privilege application role + RLS hardening
--
-- Problem this fixes:
--   Until now the backend connected as `taskforge`, the PostgreSQL bootstrap
--   SUPERUSER. Superusers bypass Row-Level Security unconditionally — even with
--   FORCE ROW LEVEL SECURITY — so every V7 policy was silently ignored at runtime.
--
-- The fix has two roles:
--   taskforge      → owns the schema, runs Flyway migrations (this file).
--   taskforge_app  → what the running backend connects as. Not a superuser, not the
--                    table owner, NOBYPASSRLS → every policy below applies to it.
--
-- The LOGIN + password for taskforge_app are provisioned outside Flyway
-- (infra/init-db.sql for docker-compose, PostgresTestContainer for tests) so no
-- real credential lives in a migration. If the role does not exist yet, we create
-- it NOLOGIN here so the GRANTs below still succeed; the backend will then fail
-- fast at startup with an authentication error until the role is given a password.
-- ─────────────────────────────────────────────────────────────────────────────

DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'taskforge_app') THEN
        CREATE ROLE taskforge_app NOLOGIN NOSUPERUSER NOBYPASSRLS;
    END IF;
END $$;

-- ── Privileges ───────────────────────────────────────────────────────────────
-- Plain DML only: no TRUNCATE, no DDL, no ownership.
GRANT USAGE ON SCHEMA public TO taskforge_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA public TO taskforge_app;
GRANT USAGE, SELECT ON ALL SEQUENCES IN SCHEMA public TO taskforge_app;

-- Tables created by later migrations (run as the migration user) get the same grants.
ALTER DEFAULT PRIVILEGES IN SCHEMA public
    GRANT SELECT, INSERT, UPDATE, DELETE ON TABLES TO taskforge_app;
ALTER DEFAULT PRIVILEGES IN SCHEMA public
    GRANT USAGE, SELECT ON SEQUENCES TO taskforge_app;

-- The app has no business touching migration history.
REVOKE ALL ON TABLE flyway_schema_history FROM taskforge_app;

-- audit_logs is append-only (AGENTS.md rule) — enforce it with privileges, not just code.
REVOKE UPDATE, DELETE ON TABLE audit_logs FROM taskforge_app;

-- ── Policy fix: empty-string GUC ─────────────────────────────────────────────
-- current_setting('app.current_tenant_id', TRUE) returns NULL only if the variable
-- was NEVER set on this connection. Once a pooled connection has run a transaction
-- with SET LOCAL / set_config(..., true), the variable reverts to '' (empty string)
-- afterwards — and ''::uuid raises "invalid input syntax for type uuid".
-- NULLIF(..., '') turns that into NULL, so "no tenant context" means "no rows"
-- instead of an error, regardless of the connection's history.
DO $$
DECLARE
    t TEXT;
BEGIN
    FOREACH t IN ARRAY ARRAY[
        'tenant_users', 'projects', 'tasks', 'comments', 'labels',
        'subscriptions', 'usage_records', 'audit_logs', 'api_keys',
        'notifications', 'task_embeddings'
    ]
    LOOP
        EXECUTE format('DROP POLICY tenant_isolation_policy ON %I', t);
        EXECUTE format(
            'CREATE POLICY tenant_isolation_policy ON %I '
            'USING (tenant_id = NULLIF(current_setting(''app.current_tenant_id'', TRUE), '''')::uuid)',
            t);
    END LOOP;
END $$;

DROP POLICY tenant_isolation_policy ON task_labels;
CREATE POLICY tenant_isolation_policy ON task_labels
    USING (
        EXISTS (
            SELECT 1 FROM tasks t
            WHERE t.id = task_labels.task_id
              AND t.tenant_id = NULLIF(current_setting('app.current_tenant_id', TRUE), '')::uuid
        )
    );

-- ── tenant_users: a user may read their OWN memberships across tenants ───────
-- Login, token refresh and switch-tenant must list a user's tenants BEFORE any
-- tenant is selected. Permissive policies are OR-ed, so a row is visible if it is
-- in the current tenant OR it belongs to the current user. FOR SELECT only — this
-- policy never lets a user insert/update/delete their own membership (e.g. promote
-- themselves to ADMIN).
CREATE POLICY tenant_users_self_select ON tenant_users
    FOR SELECT
    USING (user_id = NULLIF(current_setting('app.current_user_id', TRUE), '')::uuid);

-- ── api_keys: look up a key by its hash before the tenant is known ───────────
-- ApiKeyAuthenticationFilter only learns the tenant FROM the key row. The caller
-- binds app.api_key_hash to SHA-256(presented key) for the lookup; the policy then
-- exposes exactly the row whose hash matches — never any other tenant's keys.
CREATE POLICY api_keys_lookup_by_hash ON api_keys
    FOR SELECT
    USING (key_hash = NULLIF(current_setting('app.api_key_hash', TRUE), ''));
