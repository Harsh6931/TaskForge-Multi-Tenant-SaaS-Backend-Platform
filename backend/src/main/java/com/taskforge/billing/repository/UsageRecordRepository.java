package com.taskforge.billing.repository;

import com.taskforge.billing.entity.UsageMetric;
import com.taskforge.billing.entity.UsageRecord;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * UsageRecordRepository — data access for the {@link UsageRecord} entity.
 *
 * <p><b>RLS note:</b>
 * {@code usage_records} is RLS-protected (V7 migration). Queries automatically scope
 * to the current tenant. The explicit {@code tenantId} parameter in the query methods
 * below is still passed for clarity and to support the webhook handler context where
 * no RLS session variable may be set.
 *
 * <p><b>Usage pattern:</b>
 * One record per (tenant, metric, billing period). Usage accumulates within a period;
 * a new row is inserted when a new billing period begins. The repository does not
 * hard-delete records — historical usage data is preserved for analytics.
 */
@Repository
public interface UsageRecordRepository extends JpaRepository<UsageRecord, UUID> {

    /**
     * Find the usage record for a specific tenant, metric, and billing period that
     * covers the given point in time.
     *
     * <p>The query finds the record where {@code period_start <= at < period_end},
     * meaning the record whose window contains the given instant.
     * Returns empty if no record exists yet for the current billing period — in that
     * case, the caller should create a new UsageRecord with value = 0 (or 1 if
     * recording the first event).
     *
     * <p><b>Example (Phase 8 usage):</b>
     * <pre>
     *   // Find the current month's API_CALLS record for a tenant:
     *   usageRecordRepository.findCurrentPeriodRecord(
     *       tenantId, UsageMetric.API_CALLS, Instant.now()
     *   )
     * </pre>
     *
     * @param tenantId the tenant whose usage we're querying
     * @param metric   the resource type (API_CALLS or STORAGE_MB)
     * @param at       the point in time to look up (typically {@code Instant.now()})
     * @return the usage record covering {@code at}, or empty if none exists
     */
    @Query("""
            SELECT u FROM UsageRecord u
            WHERE u.tenantId = :tenantId
              AND u.metric   = :metric
              AND u.periodStart <= :at
              AND u.periodEnd    > :at
            """)
    Optional<UsageRecord> findCurrentPeriodRecord(
            @Param("tenantId") UUID tenantId,
            @Param("metric") UsageMetric metric,
            @Param("at") Instant at
    );

    /**
     * Atomically increments the usage counter for an existing record.
     *
     * <p>Used in Phase 8's API-call tracking filter to increment the {@code API_CALLS}
     * counter on every request. The native UPDATE is preferred over a load-increment-save
     * cycle to avoid lost updates under concurrent requests.
     *
     * <p><b>Why @Modifying?</b>
     * Spring Data requires {@code @Modifying} on any JPQL/native query that writes data.
     * The {@code clearAutomatically = true} option evicts the updated entity from the
     * persistence context so subsequent reads see the fresh value, not a stale cache.
     *
     * @param id        the usage record's UUID primary key
     * @param increment the amount to add (typically 1 for API calls)
     */
    @Modifying(clearAutomatically = true)
    @Query("UPDATE UsageRecord u SET u.value = u.value + :increment WHERE u.id = :id")
    void incrementValue(@Param("id") UUID id, @Param("increment") int increment);
}
