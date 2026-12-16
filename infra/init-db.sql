-- Run once at DB initialisation to enable the pgvector extension.
-- This script is executed by the postgres Docker image via /docker-entrypoint-initdb.d/
-- NOTE: it only runs on an EMPTY data volume. On an existing volume, run
-- `docker compose down -v` (wipes local data) or execute the CREATE ROLE below by hand.
CREATE EXTENSION IF NOT EXISTS vector;
CREATE EXTENSION IF NOT EXISTS "uuid-ossp";
CREATE EXTENSION IF NOT EXISTS pg_trgm;   -- for full-text search trigrams

-- Least-privilege role the backend connects as at runtime.
-- `taskforge` (POSTGRES_USER) is a SUPERUSER and bypasses Row-Level Security, so it is
-- used only for Flyway migrations. Table grants for this role live in V10 migration.
-- Local-dev password only — set a real secret via DB_PASSWORD in any deployed environment.
CREATE ROLE taskforge_app LOGIN NOSUPERUSER NOBYPASSRLS PASSWORD 'taskforge_app';
