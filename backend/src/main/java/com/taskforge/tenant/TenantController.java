package com.taskforge.tenant;

import com.taskforge.auth.dto.TenantSummary;
import com.taskforge.tenant.dto.AddMemberRequest;
import com.taskforge.tenant.dto.CreateTenantRequest;
import com.taskforge.tenant.dto.MemberResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

/**
 * Workspace endpoints. API keys are excluded from both: creating workspaces and granting
 * membership are actions a person should take, not an integration.
 */
@RestController
@RequestMapping("/tenants")
@RequiredArgsConstructor
public class TenantController {

    private final TenantService tenantService;

    /** Any logged-in user — including a brand-new one with no workspace yet. */
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("isAuthenticated() and !hasRole('API_KEY')")
    public TenantSummary createTenant(@Valid @RequestBody CreateTenantRequest request,
                                      @AuthenticationPrincipal UUID userId) {
        return tenantService.createTenant(userId, request);
    }

    /** RBAC: "Invite user to tenant" — ADMIN and MANAGER. */
    @PostMapping("/members")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAnyRole('ADMIN', 'MANAGER') and !hasRole('API_KEY')")
    public MemberResponse addMember(@Valid @RequestBody AddMemberRequest request, Authentication auth) {
        boolean callerIsAdmin = auth.getAuthorities().stream()
                .anyMatch(a -> "ROLE_ADMIN".equals(a.getAuthority()));
        return tenantService.addMember(TenantContextHolder.getTenantId(), callerIsAdmin, request);
    }
}
