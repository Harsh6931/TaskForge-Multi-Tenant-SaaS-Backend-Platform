package com.taskforge.tenant;

import com.taskforge.auth.dto.TenantSummary;
import com.taskforge.billing.BillingService;
import com.taskforge.billing.UsageGuard;
import com.taskforge.billing.entity.Plan;
import com.taskforge.common.exception.PlanLimitExceededException;
import com.taskforge.common.exception.ResourceConflictException;
import com.taskforge.common.exception.TenantAccessDeniedException;
import com.taskforge.tenant.dto.AddMemberRequest;
import com.taskforge.tenant.dto.CreateTenantRequest;
import com.taskforge.tenant.entity.Tenant;
import com.taskforge.tenant.repository.TenantRepository;
import com.taskforge.user.entity.TenantUser;
import com.taskforge.user.entity.TenantUserRole;
import com.taskforge.user.entity.User;
import com.taskforge.user.repository.TenantUserRepository;
import com.taskforge.user.repository.UserRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@DisplayName("TenantService — workspace creation and members")
class TenantServiceTest {

    @Mock TenantRepository     tenantRepository;
    @Mock TenantUserRepository tenantUserRepository;
    @Mock UserRepository       userRepository;
    @Mock BillingService       billingService;
    @Mock UsageGuard           usageGuard;
    @Mock DbSessionContext     dbSessionContext;
    @Mock JdbcTemplate         jdbcTemplate;
    @InjectMocks TenantService tenantService;

    private final UUID userId = UUID.randomUUID();
    private final UUID tenantId = UUID.randomUUID();

    private User user(String email) {
        User u = new User();
        u.setId(UUID.randomUUID());
        u.setEmail(email);
        u.setFullName("Someone");
        return u;
    }

    @Test
    @DisplayName("createTenant: FREE plan, creator becomes ADMIN, tenant bound before the membership insert")
    void createTenant_freePlan_creatorIsAdmin() {
        Plan free = Plan.builder().id(UUID.randomUUID()).name("FREE").build();
        when(userRepository.findById(userId)).thenReturn(Optional.of(user("a@x.test")));
        when(jdbcTemplate.queryForObject(TenantService.SLUG_TAKEN_SQL, Boolean.class, "acme")).thenReturn(false);
        when(billingService.freePlan()).thenReturn(free);
        when(tenantRepository.saveAndFlush(any(Tenant.class))).thenAnswer(inv -> {
            Tenant t = inv.getArgument(0);
            t.setId(tenantId);
            return t;
        });

        TenantSummary summary = tenantService.createTenant(userId, new CreateTenantRequest("Acme", "acme"));

        assertThat(summary.role()).isEqualTo(TenantUserRole.ADMIN);
        ArgumentCaptor<Tenant> tenant = ArgumentCaptor.forClass(Tenant.class);
        verify(tenantRepository).saveAndFlush(tenant.capture());
        assertThat(tenant.getValue().getPlanId()).isEqualTo(free.getId());

        InOrder order = inOrder(dbSessionContext, tenantUserRepository);
        order.verify(dbSessionContext).bindTenant(tenantId);
        order.verify(tenantUserRepository).save(argThat(tu -> tu.getRole() == TenantUserRole.ADMIN));
    }

    @Test
    @DisplayName("createTenant: slug taken (even by a deleted workspace) → 409, nothing saved")
    void createTenant_slugTaken_409() {
        when(userRepository.findById(userId)).thenReturn(Optional.of(user("a@x.test")));
        when(jdbcTemplate.queryForObject(TenantService.SLUG_TAKEN_SQL, Boolean.class, "acme")).thenReturn(true);

        assertThatThrownBy(() -> tenantService.createTenant(userId, new CreateTenantRequest("Acme", "acme")))
                .isInstanceOf(ResourceConflictException.class);
        verify(tenantRepository, never()).saveAndFlush(any());
    }

    @Test
    @DisplayName("addMember: MANAGER granting ADMIN → 403 before any limit check or write")
    void addMember_managerGrantingAdmin_403() {
        assertThatThrownBy(() -> tenantService.addMember(tenantId, false,
                new AddMemberRequest("b@x.test", TenantUserRole.ADMIN)))
                .isInstanceOf(TenantAccessDeniedException.class);
        verifyNoInteractions(usageGuard, tenantUserRepository);
    }

    @Test
    @DisplayName("addMember: no free seat → 402 propagates, nothing saved")
    void addMember_noSeat_402() {
        doThrow(new PlanLimitExceededException("seats", 5, 5)).when(usageGuard).checkSeatLimit(tenantId);

        assertThatThrownBy(() -> tenantService.addMember(tenantId, true,
                new AddMemberRequest("b@x.test", TenantUserRole.MEMBER)))
                .isInstanceOf(PlanLimitExceededException.class);
        verify(tenantUserRepository, never()).save(any());
    }

    @Test
    @DisplayName("addMember: already a member → 409")
    void addMember_alreadyMember_409() {
        User bob = user("b@x.test");
        when(userRepository.findByEmail("b@x.test")).thenReturn(Optional.of(bob));
        when(tenantUserRepository.findByTenantIdAndUserId(tenantId, bob.getId()))
                .thenReturn(Optional.of(new TenantUser()));

        assertThatThrownBy(() -> tenantService.addMember(tenantId, true,
                new AddMemberRequest("b@x.test", TenantUserRole.MEMBER)))
                .isInstanceOf(ResourceConflictException.class);
    }

    @Test
    @DisplayName("addMember: MANAGER adding a MEMBER within the seat limit → saved")
    void addMember_managerAddsMember_ok() {
        User bob = user("b@x.test");
        when(userRepository.findByEmail("b@x.test")).thenReturn(Optional.of(bob));
        when(tenantUserRepository.findByTenantIdAndUserId(tenantId, bob.getId())).thenReturn(Optional.empty());

        var response = tenantService.addMember(tenantId, false, new AddMemberRequest("b@x.test", TenantUserRole.MEMBER));

        assertThat(response.role()).isEqualTo(TenantUserRole.MEMBER);
        verify(usageGuard).checkSeatLimit(tenantId);
        verify(tenantUserRepository).save(any(TenantUser.class));
    }
}
