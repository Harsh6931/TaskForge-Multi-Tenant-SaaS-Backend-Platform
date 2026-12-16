package com.taskforge.billing;

import com.taskforge.billing.entity.Plan;
import com.taskforge.common.exception.PlanLimitExceededException;
import com.taskforge.common.exception.ResourceNotFoundException;
import com.taskforge.project.repository.ProjectRepository;
import com.taskforge.tenant.entity.Tenant;
import com.taskforge.tenant.repository.TenantRepository;
import com.taskforge.user.repository.TenantUserRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

/**
 * UsageGuard — enforces plan limits. Every check runs BEFORE the write it protects and
 * throws {@link PlanLimitExceededException} (→ 402 Payment Required) when the plan is full.
 *
 * <p><b>Which limits, and why only these:</b>
 * <ul>
 *   <li><b>projects</b> — the main thing teams pay for (checked on project creation)</li>
 *   <li><b>seats</b> — members in the workspace (checked when inviting)</li>
 *   <li><b>api_calls</b> — requests made with an API key per calendar month (UTC).
 *       Requests from the web app (JWT) are not metered: the quota prices programmatic
 *       integrations, and per-minute abuse protection for everyone is Phase 8's job.</li>
 * </ul>
 * Tasks are deliberately unlimited (no {@code max_tasks} in the schema), and storage is not
 * enforced yet because nothing in the product stores files.
 *
 * <p><b>Race safety:</b> count-then-insert is racy — two requests can both see 2/3 and
 * both insert. Project and seat checks therefore lock the tenant row
 * ({@code SELECT ... FOR UPDATE}) first, serialising them per tenant; that is why they
 * require the caller's transaction ({@code MANDATORY}) — a lock released before the
 * insert would protect nothing. API calls use one atomic upsert instead (see below).
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class UsageGuard {

    /**
     * Increment this month's API-call counter only while it is below the limit, in one
     * statement. If the counter is already at the limit, the WHERE fails, no row is
     * returned and the call is refused. Concurrent calls queue on the row lock, so the
     * counter can never pass the limit and no increment is lost.
     */
    static final String RECORD_API_CALL_SQL = """
            INSERT INTO usage_records (tenant_id, metric, value, period_start, period_end)
            VALUES (?, 'API_CALLS'::usage_metric, 1, ?, ?)
            ON CONFLICT (tenant_id, metric, period_start)
            DO UPDATE SET value = usage_records.value + 1
                WHERE usage_records.value < ?
            RETURNING value
            """;

    private final BillingService       billingService;
    private final TenantRepository     tenantRepository;
    private final ProjectRepository    projectRepository;
    private final TenantUserRepository tenantUserRepository;
    private final JdbcTemplate         jdbcTemplate;
    private final Clock                clock;

    /** Call first thing in project creation, inside its transaction. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void checkProjectLimit(UUID tenantId) {
        Plan plan = lockTenantAndLoadPlan(tenantId);
        // Project has @Where(deleted_at IS NULL): soft-deleted projects free their slot.
        long current = projectRepository.countByTenantId(tenantId);
        if (current >= plan.getMaxProjects()) {
            throw new PlanLimitExceededException("projects", current, plan.getMaxProjects());
        }
    }

    /** Call first thing when adding a member, inside that transaction. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void checkSeatLimit(UUID tenantId) {
        Plan plan = lockTenantAndLoadPlan(tenantId);
        long current = tenantUserRepository.countByTenantId(tenantId);
        if (current >= plan.getMaxSeats()) {
            throw new PlanLimitExceededException("seats", current, plan.getMaxSeats());
        }
    }

    /** Counts one API-key request against this month's quota, or refuses it. */
    @Transactional
    public void recordApiCall(UUID tenantId) {
        Tenant tenant = tenantRepository.findById(tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("Tenant", tenantId));
        int limit = billingService.planFor(tenant).getMaxApiCallsMonth();
        if (limit <= 0) {
            throw new PlanLimitExceededException("api_calls", 0, limit);
        }

        YearMonth month = YearMonth.now(clock.withZone(ZoneOffset.UTC));
        Instant periodStart = month.atDay(1).atStartOfDay(ZoneOffset.UTC).toInstant();
        Instant periodEnd   = month.plusMonths(1).atDay(1).atStartOfDay(ZoneOffset.UTC).toInstant();

        List<Integer> counted = jdbcTemplate.queryForList(RECORD_API_CALL_SQL, Integer.class,
                tenantId, Timestamp.from(periodStart), Timestamp.from(periodEnd), limit);
        if (counted.isEmpty()) {
            throw new PlanLimitExceededException("api_calls", limit, limit);
        }
    }

    private Plan lockTenantAndLoadPlan(UUID tenantId) {
        Tenant tenant = tenantRepository.findByIdForUpdate(tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("Tenant", tenantId));
        return billingService.planFor(tenant);
    }
}
