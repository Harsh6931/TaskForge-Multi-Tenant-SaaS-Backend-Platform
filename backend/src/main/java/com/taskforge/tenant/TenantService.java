package com.taskforge.tenant;

import com.taskforge.auth.dto.TenantSummary;
import com.taskforge.billing.BillingService;
import com.taskforge.billing.UsageGuard;
import com.taskforge.common.exception.ResourceConflictException;
import com.taskforge.common.exception.ResourceNotFoundException;
import com.taskforge.common.exception.TenantAccessDeniedException;
import com.taskforge.tenant.dto.AddMemberRequest;
import com.taskforge.tenant.dto.CreateTenantRequest;
import com.taskforge.tenant.dto.MemberResponse;
import com.taskforge.tenant.entity.Tenant;
import com.taskforge.tenant.repository.TenantRepository;
import com.taskforge.user.entity.TenantUser;
import com.taskforge.user.entity.TenantUserRole;
import com.taskforge.user.entity.User;
import com.taskforge.user.repository.TenantUserRepository;
import com.taskforge.user.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

/**
 * TenantService — creating workspaces and adding members.
 *
 * <p>Before Phase 4 nothing could create a tenant through the API, so a new user could
 * never reach any tenant-scoped endpoint. Adding members is also where the plan's seat
 * limit applies.
 */
@Service
@Transactional
@RequiredArgsConstructor
@Slf4j
public class TenantService {

    /** Includes soft-deleted tenants: their slug still occupies the unique index. */
    static final String SLUG_TAKEN_SQL = "SELECT EXISTS (SELECT 1 FROM tenants WHERE slug = ?)";

    private final TenantRepository     tenantRepository;
    private final TenantUserRepository tenantUserRepository;
    private final UserRepository       userRepository;
    private final BillingService       billingService;
    private final UsageGuard           usageGuard;
    private final DbSessionContext     dbSessionContext;
    private final JdbcTemplate         jdbcTemplate;

    /**
     * Creates a workspace on the FREE plan with the caller as its ADMIN. The caller then
     * calls POST /auth/switch-tenant/{id} to get a token scoped to it.
     */
    public TenantSummary createTenant(UUID userId, CreateTenantRequest request) {
        User creator = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("User", userId));

        if (Boolean.TRUE.equals(jdbcTemplate.queryForObject(SLUG_TAKEN_SQL, Boolean.class, request.slug()))) {
            throw new ResourceConflictException("The workspace URL '" + request.slug() + "' is already taken");
        }

        Tenant tenant = tenantRepository.saveAndFlush(Tenant.builder()
                .name(request.name())
                .slug(request.slug())
                .planId(billingService.freePlan().getId())
                .build());

        // The caller's token is scoped to another tenant (or none). RLS only accepts a
        // tenant_users row for the tenant bound to this transaction, so bind the new one.
        dbSessionContext.bindTenant(tenant.getId());
        tenantUserRepository.save(TenantUser.builder()
                .tenant(tenant)
                .user(creator)
                .role(TenantUserRole.ADMIN)
                .build());

        log.info("Tenant created: tenantId={} slug={} by userId={}", tenant.getId(), tenant.getSlug(), userId);
        return new TenantSummary(tenant.getId(), tenant.getName(), tenant.getSlug(), TenantUserRole.ADMIN);
    }

    /**
     * Adds an existing user to the current workspace.
     *
     * <p>A MANAGER may add MEMBERs and VIEWERs only. Letting a MANAGER hand out ADMIN or
     * MANAGER would let them grant themselves a stronger accomplice — and "change user
     * role" is ADMIN-only in docs/RBAC.md.
     */
    public MemberResponse addMember(UUID tenantId, boolean callerIsAdmin, AddMemberRequest request) {
        boolean privilegedRole = request.role() == TenantUserRole.ADMIN || request.role() == TenantUserRole.MANAGER;
        if (privilegedRole && !callerIsAdmin) {
            throw new TenantAccessDeniedException("Only an ADMIN can add members with the ADMIN or MANAGER role");
        }

        usageGuard.checkSeatLimit(tenantId); // 402 if the plan has no free seat

        User invitee = userRepository.findByEmail(request.email())
                .orElseThrow(() -> new ResourceNotFoundException("No registered user with email " + request.email()));
        if (tenantUserRepository.findByTenantIdAndUserId(tenantId, invitee.getId()).isPresent()) {
            throw new ResourceConflictException(request.email() + " is already a member of this workspace");
        }

        tenantUserRepository.save(TenantUser.builder()
                .tenant(tenantRepository.getReferenceById(tenantId))
                .user(invitee)
                .role(request.role())
                .build());

        log.info("Member added: tenantId={} userId={} role={}", tenantId, invitee.getId(), request.role());
        return new MemberResponse(invitee.getId(), invitee.getEmail(), invitee.getFullName(), request.role());
    }
}
