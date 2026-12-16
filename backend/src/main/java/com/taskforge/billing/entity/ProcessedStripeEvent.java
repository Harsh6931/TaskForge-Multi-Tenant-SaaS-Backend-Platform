package com.taskforge.billing.entity;

import jakarta.persistence.*;
import lombok.*;

import java.time.Instant;

/**
 * ProcessedStripeEvent — idempotency log for Stripe webhook events.
 *
 * <p><b>Why this table exists:</b>
 * Stripe guarantees <em>at-least-once</em> webhook delivery. On network timeouts or
 * 5xx responses, Stripe retries the same event multiple times. Without idempotency,
 * a retried {@code customer.subscription.created} would duplicate the subscription record
 * or overwrite billing state incorrectly.
 *
 * <p><b>Optimistic insert pattern:</b>
 * The webhook handler attempts to {@code INSERT} a new row with the Stripe event ID as
 * the primary key <em>before</em> processing the event:
 * <ol>
 *   <li>If the INSERT succeeds → first delivery → process the event normally.</li>
 *   <li>If the INSERT throws {@code DataIntegrityViolationException} (duplicate PK)
 *       → already processed → return 200 immediately, skip reprocessing.</li>
 * </ol>
 *
 * <p><b>Why use the Stripe event ID as PK instead of a generated UUID?</b>
 * Stripe event IDs are globally unique strings ({@code evt_1AbcXyz...}). Using them
 * directly as the PK gives an atomic duplicate-prevention constraint at the DB level.
 * A {@code SELECT ... WHERE event_id = ?} before INSERT would create a TOCTOU race window;
 * the optimistic-insert approach eliminates it — two concurrent threads for the same
 * event will both attempt INSERT, but only one will succeed.
 *
 * <p><b>No soft-delete, no tenant_id:</b>
 * These are infrastructure records, not tenant data. They are retained indefinitely
 * as an audit trail of received Stripe events.
 */
@Entity
@Table(name = "processed_stripe_events")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
public class ProcessedStripeEvent {

    /**
     * Stripe's globally unique event identifier (e.g., {@code evt_1AbcXyz1234567890}).
     * Used as the natural primary key — guarantees each event is stored at most once.
     */
    @Id
    @Column(name = "event_id", nullable = false, length = 255)
    private String eventId;

    /**
     * Wall-clock time when this event was first received and processed.
     * Useful for auditing webhook processing lag.
     */
    @Column(name = "processed_at", nullable = false)
    private Instant processedAt;

    /**
     * Sets {@code processedAt} to now on INSERT.
     */
    @PrePersist
    void prePersist() {
        this.processedAt = Instant.now();
    }
}
