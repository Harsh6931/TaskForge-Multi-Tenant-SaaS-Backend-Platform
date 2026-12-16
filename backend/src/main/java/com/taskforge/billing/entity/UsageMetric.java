package com.taskforge.billing.entity;

/**
 * UsageMetric — the types of resource consumption tracked per tenant per billing period.
 *
 * <p><b>How usage is tracked:</b>
 * Each metric has a corresponding {@link UsageRecord} row per tenant per billing period.
 * The {@code value} column holds the running total for that period.
 *
 * <p><b>Current metrics:</b>
 * <ul>
 *   <li>{@code API_CALLS}  — total API requests made this month. Compared against
 *       {@link Plan#getMaxApiCallsMonth()} in Phase 8's rate limiter / usage guard.</li>
 *   <li>{@code STORAGE_MB} — total storage consumed in megabytes. Compared against
 *       {@link Plan#getMaxStorageMb()}. Full enforcement deferred to when file-upload
 *       features are added in a later phase.</li>
 * </ul>
 *
 * <p><b>Why an enum instead of a VARCHAR?</b>
 * The set of metrics is finite and controlled — an enum prevents typos in metric names,
 * enables exhaustive switch coverage in service code, and maps cleanly to the PostgreSQL
 * {@code usage_metric} ENUM type created in V3 migration.
 */
public enum UsageMetric {
    API_CALLS,
    STORAGE_MB
}
