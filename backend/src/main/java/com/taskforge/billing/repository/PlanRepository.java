package com.taskforge.billing.repository;

import com.taskforge.billing.entity.Plan;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Optional;
import java.util.UUID;

/**
 * PlanRepository — data access for the {@link Plan} entity.
 *
 * <p><b>No RLS:</b>
 * {@code plans} is a global reference table with no {@code tenant_id} column and no RLS
 * policy (V7 migration explicitly lists it as excluded). All tenants see the same plans.
 *
 * <p><b>Primary usage patterns:</b>
 * <ul>
 *   <li>{@code findAll()} — power the {@code GET /billing/plans} public endpoint.</li>
 *   <li>{@code findByName("FREE")} — look up the FREE plan when downgrading a tenant
 *       after subscription cancellation.</li>
 *   <li>{@code findById(planId)} — validate the requested plan exists before creating
 *       a Stripe checkout session.</li>
 * </ul>
 */
@Repository
public interface PlanRepository extends JpaRepository<Plan, UUID> {

    /**
     * Find a plan by its tier name (e.g., "FREE", "PRO", "ENTERPRISE").
     *
     * <p>Used in two scenarios:
     * <ol>
     *   <li>Cancellation webhook: fetch the FREE plan to downgrade the tenant.</li>
     *   <li>Webhook plan-name resolution: Stripe metadata contains the plan name string;
     *       this method converts it back to a {@link Plan} entity.</li>
     * </ol>
     *
     * @param name the exact plan tier name (case-sensitive, matches V9 seed data)
     * @return the plan, or empty if the name doesn't match any seeded tier
     */
    Optional<Plan> findByName(String name);
}
