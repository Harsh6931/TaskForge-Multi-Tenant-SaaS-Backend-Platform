package com.taskforge.tenant;

import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import jakarta.persistence.EntityTransaction;
import org.hibernate.Session;
import org.springframework.orm.jpa.EntityManagerHolder;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.sql.PreparedStatement;
import java.util.UUID;

/**
 * TenantAwareJpaTransactionManager — binds the request's tenant and user to the
 * PostgreSQL connection at the start of EVERY transaction, so RLS policies see them.
 *
 * <p><b>Why here and not in each service?</b>
 * The previous design required every service method to remember to call
 * {@code applyTenantContext()} — and none did, so RLS never had a tenant to check.
 * Every database access in Spring goes through a transaction manager (Spring Data
 * repository methods are themselves {@code @Transactional}), so hooking {@code doBegin}
 * makes the binding impossible to forget.
 *
 * <p><b>Why {@code set_config(name, value, true)} and not {@code SET LOCAL}?</b>
 * Both are transaction-scoped (the {@code true} = "local"), and both are automatically
 * undone at COMMIT/ROLLBACK, so a pooled connection never carries a tenant into the next
 * request. But {@code SET} does not accept bind parameters, while {@code set_config} is an
 * ordinary function call — the UUID is passed as a parameter, never concatenated into SQL.
 *
 * <p>When no tenant or user is known (public endpoints such as login), nothing is bound and
 * every RLS-protected table returns zero rows: the safe default.
 */
public class TenantAwareJpaTransactionManager extends JpaTransactionManager {

    static final String BIND_CONTEXT_SQL =
            "SELECT set_config('app.current_tenant_id', ?, true), " +
            "       set_config('app.current_user_id',   ?, true)";

    public TenantAwareJpaTransactionManager(EntityManagerFactory emf) {
        super(emf);
    }

    @Override
    protected void doBegin(Object transaction, TransactionDefinition definition) {
        super.doBegin(transaction, definition);

        UUID tenantId = TenantContextHolder.getTenantId();
        UUID userId   = TenantContextHolder.getUserId();
        if (tenantId == null && userId == null) {
            return;
        }

        EntityManagerHolder holder = (EntityManagerHolder)
                TransactionSynchronizationManager.getResource(obtainEntityManagerFactory());
        EntityManager em = holder.getEntityManager();

        try {
            em.unwrap(Session.class).doWork(connection -> {
                try (PreparedStatement ps = connection.prepareStatement(BIND_CONTEXT_SQL)) {
                    ps.setString(1, tenantId == null ? "" : tenantId.toString());
                    ps.setString(2, userId   == null ? "" : userId.toString());
                    ps.execute();
                }
            });
        } catch (RuntimeException ex) {
            // The transaction is already open: roll it back and release the connection
            // rather than leaking it, then fail — never run a query without the context.
            EntityTransaction tx = em.getTransaction();
            if (tx.isActive()) {
                tx.rollback();
            }
            doCleanupAfterCompletion(transaction);
            throw new CannotCreateTransactionException(
                    "Could not bind tenant context to the database session", ex);
        }
    }
}
