package com.taskforge.billing;

import com.taskforge.billing.entity.Plan;
import com.taskforge.common.exception.PlanLimitExceededException;
import com.taskforge.common.exception.ResourceNotFoundException;
import com.taskforge.project.repository.ProjectRepository;
import com.taskforge.tenant.entity.Tenant;
import com.taskforge.tenant.repository.TenantRepository;
import com.taskforge.user.repository.TenantUserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@DisplayName("UsageGuard — plan limit enforcement")
class UsageGuardTest {

    @Mock BillingService       billingService;
    @Mock TenantRepository     tenantRepository;
    @Mock ProjectRepository    projectRepository;
    @Mock TenantUserRepository tenantUserRepository;
    @Mock JdbcTemplate         jdbcTemplate;

    /** Mid-March 2026 → the March billing period. */
    private final Clock clock = Clock.fixed(Instant.parse("2026-03-15T10:00:00Z"), ZoneOffset.UTC);

    private UsageGuard guard;
    private UUID tenantId;
    private Tenant tenant;
    private Plan plan;

    @BeforeEach
    void setUp() {
        guard = new UsageGuard(billingService, tenantRepository, projectRepository,
                tenantUserRepository, jdbcTemplate, clock);
        tenantId = UUID.randomUUID();
        tenant = new Tenant();
        tenant.setId(tenantId);
        plan = Plan.builder().name("FREE").maxProjects(3).maxSeats(5).maxApiCallsMonth(1000).build();
    }

    private void tenantOnPlan() {
        when(tenantRepository.findByIdForUpdate(tenantId)).thenReturn(Optional.of(tenant));
        when(billingService.planFor(tenant)).thenReturn(plan);
    }

    // ── projects ─────────────────────────────────────────────────────────────

    @Test
    @DisplayName("projects: 2 of 3 used → allowed")
    void projectLimit_belowLimit_allows() {
        tenantOnPlan();
        when(projectRepository.countByTenantId(tenantId)).thenReturn(2L);

        assertThatCode(() -> guard.checkProjectLimit(tenantId)).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("projects: 3 of 3 used → 402 with limitType/current/maximum")
    void projectLimit_atLimit_throwsWithDetails() {
        tenantOnPlan();
        when(projectRepository.countByTenantId(tenantId)).thenReturn(3L);

        assertThatThrownBy(() -> guard.checkProjectLimit(tenantId))
                .isInstanceOfSatisfying(PlanLimitExceededException.class, ex -> {
                    assertThat(ex.getLimitType()).isEqualTo("projects");
                    assertThat(ex.getCurrent()).isEqualTo(3);
                    assertThat(ex.getMaximum()).isEqualTo(3);
                });
    }

    @Test
    @DisplayName("projects: already above the limit (e.g. after a downgrade) → 402")
    void projectLimit_aboveLimit_throws() {
        tenantOnPlan();
        when(projectRepository.countByTenantId(tenantId)).thenReturn(7L);

        assertThatThrownBy(() -> guard.checkProjectLimit(tenantId))
                .isInstanceOf(PlanLimitExceededException.class);
    }

    @Test
    @DisplayName("projects: locks the tenant row (FOR UPDATE) instead of a plain read")
    void projectLimit_locksTenantRow() {
        tenantOnPlan();
        when(projectRepository.countByTenantId(tenantId)).thenReturn(0L);

        guard.checkProjectLimit(tenantId);

        verify(tenantRepository).findByIdForUpdate(tenantId);
        verify(tenantRepository, never()).findById(any());
    }

    @Test
    @DisplayName("projects: unknown tenant → 404")
    void projectLimit_unknownTenant_throws404() {
        when(tenantRepository.findByIdForUpdate(tenantId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> guard.checkProjectLimit(tenantId))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    // ── seats ────────────────────────────────────────────────────────────────

    @Test
    @DisplayName("seats: 4 of 5 used → allowed")
    void seatLimit_belowLimit_allows() {
        tenantOnPlan();
        when(tenantUserRepository.countByTenantId(tenantId)).thenReturn(4L);

        assertThatCode(() -> guard.checkSeatLimit(tenantId)).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("seats: 5 of 5 used → 402 seats")
    void seatLimit_atLimit_throws() {
        tenantOnPlan();
        when(tenantUserRepository.countByTenantId(tenantId)).thenReturn(5L);

        assertThatThrownBy(() -> guard.checkSeatLimit(tenantId))
                .isInstanceOfSatisfying(PlanLimitExceededException.class,
                        ex -> assertThat(ex.getLimitType()).isEqualTo("seats"));
    }

    // ── API calls ────────────────────────────────────────────────────────────

    @Test
    @DisplayName("api calls: counter incremented for the current UTC month, under the plan limit")
    void apiCall_underQuota_countsInCurrentMonth() {
        when(tenantRepository.findById(tenantId)).thenReturn(Optional.of(tenant));
        when(billingService.planFor(tenant)).thenReturn(plan);
        Timestamp march = Timestamp.from(Instant.parse("2026-03-01T00:00:00Z"));
        Timestamp april = Timestamp.from(Instant.parse("2026-04-01T00:00:00Z"));
        when(jdbcTemplate.queryForList(UsageGuard.RECORD_API_CALL_SQL, Integer.class, tenantId, march, april, 1000))
                .thenReturn(List.of(42));

        assertThatCode(() -> guard.recordApiCall(tenantId)).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("api calls: upsert returns no row (counter already at limit) → 402 api_calls")
    void apiCall_quotaExhausted_throws() {
        when(tenantRepository.findById(tenantId)).thenReturn(Optional.of(tenant));
        when(billingService.planFor(tenant)).thenReturn(plan);
        when(jdbcTemplate.queryForList(eq(UsageGuard.RECORD_API_CALL_SQL), eq(Integer.class),
                any(), any(), any(), any())).thenReturn(List.of());

        assertThatThrownBy(() -> guard.recordApiCall(tenantId))
                .isInstanceOfSatisfying(PlanLimitExceededException.class, ex -> {
                    assertThat(ex.getLimitType()).isEqualTo("api_calls");
                    assertThat(ex.getMaximum()).isEqualTo(1000);
                });
    }
}
