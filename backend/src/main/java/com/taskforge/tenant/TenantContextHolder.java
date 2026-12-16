package com.taskforge.tenant;

import java.util.UUID;

/**
 * TenantContextHolder — Thread-local storage for the current request's tenant and user.
 *
 * <p><b>Lifecycle:</b>
 * <ul>
 *   <li>SET   → {@code JwtAuthenticationFilter} / {@code ApiKeyAuthenticationFilter},
 *               from the verified token or key — never from a client-supplied header.</li>
 *   <li>READ  → {@link TenantAwareJpaTransactionManager} at the start of every transaction,
 *               which copies these values into PostgreSQL session variables for RLS.</li>
 *   <li>CLEAR → the same filters' {@code finally} blocks — CRITICAL to prevent thread-pool
 *               leakage where a reused thread still holds a stale tenant ID.</li>
 * </ul>
 *
 * <p><b>Why plain ThreadLocal and not InheritableThreadLocal?</b>
 * An InheritableThreadLocal copies its value into a thread when the thread is
 * <em>created</em>. Executor pools create threads once and reuse them, so a pooled
 * {@code @Async} worker would keep the tenant of whichever request happened to spawn it —
 * a cross-tenant leak. Background work must receive the tenant ID explicitly instead.
 */
public final class TenantContextHolder {

    private static final ThreadLocal<UUID> TENANT_ID = new ThreadLocal<>();
    private static final ThreadLocal<UUID> USER_ID   = new ThreadLocal<>();

    private TenantContextHolder() {}

    public static void setTenantId(UUID tenantId) {
        TENANT_ID.set(tenantId);
    }

    /** Returns null if no tenant has been selected (public endpoint or tenantless user). */
    public static UUID getTenantId() {
        return TENANT_ID.get();
    }

    public static void setUserId(UUID userId) {
        USER_ID.set(userId);
    }

    /** Returns null for unauthenticated requests and for API-key requests (no user). */
    public static UUID getUserId() {
        return USER_ID.get();
    }

    /** MUST be called in a finally block at the end of every request. */
    public static void clear() {
        TENANT_ID.remove();
        USER_ID.remove();
    }
}
