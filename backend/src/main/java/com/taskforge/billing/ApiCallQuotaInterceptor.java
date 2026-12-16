package com.taskforge.billing;

import com.taskforge.tenant.TenantContextHolder;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.lang.NonNull;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

import java.util.UUID;

/**
 * Meters requests authenticated with an API key against the plan's monthly
 * {@code max_api_calls_month}. Over quota → {@link UsageGuard} throws → 402.
 *
 * <p>An MVC interceptor (not a servlet filter) because it runs after authentication has
 * populated the SecurityContext, and because exceptions thrown here go through
 * GlobalExceptionHandler, giving the same JSON 402 body as every other limit.
 */
@Component
@RequiredArgsConstructor
public class ApiCallQuotaInterceptor implements HandlerInterceptor {

    static final String API_KEY_AUTHORITY = "ROLE_API_KEY";

    private final UsageGuard usageGuard;

    @Override
    public boolean preHandle(@NonNull HttpServletRequest request,
                             @NonNull HttpServletResponse response,
                             @NonNull Object handler) {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        boolean viaApiKey = auth != null && auth.getAuthorities().stream()
                .anyMatch(a -> API_KEY_AUTHORITY.equals(a.getAuthority()));
        UUID tenantId = TenantContextHolder.getTenantId();
        if (viaApiKey && tenantId != null) {
            usageGuard.recordApiCall(tenantId);
        }
        return true;
    }
}
