package com.taskforge.billing.repository;

import com.taskforge.billing.entity.ProcessedStripeEvent;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

/**
 * ProcessedStripeEventRepository — data access for the {@link ProcessedStripeEvent} entity.
 *
 * <p><b>Idempotency pattern:</b>
 * The webhook handler uses this repository to implement the optimistic-insert idempotency
 * pattern. The primary key is the Stripe event ID (a {@code String}), not a UUID —
 * {@code JpaRepository<ProcessedStripeEvent, String>} reflects this.
 *
 * <p><b>Usage in webhook handler:</b>
 * <pre>
 *   try {
 *       processedEventRepo.save(new ProcessedStripeEvent(eventId));  // INSERT
 *       // → If the event is new, INSERT succeeds — process normally.
 *   } catch (DataIntegrityViolationException e) {
 *       // → Duplicate PK (event already processed) — skip silently, return 200.
 *       return;
 *   }
 * </pre>
 *
 * <p><b>No custom query methods needed:</b>
 * The inherited {@code save()} method from {@code JpaRepository} is the only method
 * used — the PK uniqueness constraint does all the work. No {@code existsById} check
 * before save is needed (that would introduce a TOCTOU race).
 *
 * <p><b>No RLS:</b>
 * {@code processed_stripe_events} is an infrastructure table with no {@code tenant_id}.
 * It is excluded from RLS policies in V7 migration (not listed there) and is not
 * tenant-scoped by design — Stripe event IDs are globally unique across all tenants.
 */
@Repository
public interface ProcessedStripeEventRepository extends JpaRepository<ProcessedStripeEvent, String> {
    // No custom methods — JpaRepository.save() + PK violation is the idempotency mechanism.
}
