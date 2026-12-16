package com.taskforge;

import com.taskforge.auth.JwtService;
import com.taskforge.auth.util.TokenHashUtil;
import com.taskforge.task.TaskService;
import com.taskforge.task.dto.UpdateTaskRequest;
import com.taskforge.task.repository.TaskRepository;
import com.taskforge.tenant.TenantContextHolder;
import com.taskforge.user.entity.TenantUserRole;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * TenantIsolationApiIntegrationTest — end-to-end proof of tenant isolation through
 * the real HTTP stack: signed JWTs → security filters → controllers → services →
 * the transaction manager's RLS binding → PostgreSQL policies.
 *
 * <p>The application connects as the non-superuser {@code taskforge_app} role, so
 * nothing here can pass because RLS was bypassed. The service methods under test
 * load by primary key with NO tenant filter in application code ({@code findById});
 * every 404 below is the database refusing to return another tenant's row.
 *
 * <p>Fixtures are seeded with {@code adminJdbc} (superuser), which is also used to
 * read raw rows when asserting that a blocked write changed nothing.
 */
@AutoConfigureMockMvc
@DisplayName("Tenant isolation through the HTTP API (RLS active, non-superuser connection)")
class TenantIsolationApiIntegrationTest extends AbstractIntegrationTest {

    private static final String PASSWORD = "correct-horse-battery-staple";

    @Autowired private MockMvc mockMvc;
    @Autowired private JwtService jwtService;
    @Autowired private PasswordEncoder passwordEncoder;
    @Autowired private TaskService taskService;
    @Autowired private TaskRepository taskRepository;
    @Autowired private PlatformTransactionManager transactionManager;

    private UUID tenantA, tenantB;
    private UUID alice;          // ADMIN of tenant A only
    private UUID bob;            // ADMIN of tenant B only
    private UUID projectA, projectB;
    private UUID taskA;
    private String tokenA, tokenB;

    @BeforeEach
    void seed() {
        tenantA = seedTenant("Alpha Corp", "alpha");
        tenantB = seedTenant("Beta Inc", "beta");
        alice   = seedUser("alice@alpha.test", "Alice");
        bob     = seedUser("bob@beta.test", "Bob");
        seedMembership(tenantA, alice, TenantUserRole.ADMIN);
        seedMembership(tenantB, bob, TenantUserRole.ADMIN);

        projectA = seedProject(tenantA, alice, "Alpha secret roadmap");
        projectB = seedProject(tenantB, bob, "Beta launch");
        taskA    = seedTask(tenantA, projectA, "Alpha confidential task");

        tokenA = jwtService.generateAccessToken(alice, tenantA, TenantUserRole.ADMIN);
        tokenB = jwtService.generateAccessToken(bob, tenantB, TenantUserRole.ADMIN);
    }

    // ── Reads ────────────────────────────────────────────────────────────────

    @Test
    @DisplayName("Control: tenant A reads its own task → 200 (RLS is not just blocking everything)")
    void ownTenant_canReadOwnTask() throws Exception {
        mockMvc.perform(get("/tasks/{id}", taskA).header("Authorization", bearer(tokenA)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(taskA.toString()));
    }

    @Test
    @DisplayName("Tenant B → GET tenant A's task by ID → 404")
    void otherTenant_cannotReadTaskById() throws Exception {
        mockMvc.perform(get("/tasks/{id}", taskA).header("Authorization", bearer(tokenB)))
                .andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("Tenant B → GET /projects → only its own project, never tenant A's")
    void listProjects_returnsOnlyOwnTenant() throws Exception {
        mockMvc.perform(get("/projects").header("Authorization", bearer(tokenB)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].id").value(projectB.toString()));
    }

    @Test
    @DisplayName("X-Tenant-ID header cannot override the token's tenant")
    void tenantHeader_isIgnored() throws Exception {
        mockMvc.perform(get("/tasks/{id}", taskA)
                        .header("Authorization", bearer(tokenB))
                        .header("X-Tenant-ID", tenantA.toString()))
                .andExpect(status().isNotFound());
    }

    // ── Writes ───────────────────────────────────────────────────────────────

    @Test
    @DisplayName("Tenant B → PATCH tenant A's task → 404 and the row is unchanged")
    void otherTenant_cannotUpdateTask() throws Exception {
        mockMvc.perform(patch("/tasks/{id}", taskA)
                        .header("Authorization", bearer(tokenB))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"pwned\",\"version\":0}"))
                .andExpect(status().isNotFound());

        Map<String, Object> row = adminJdbc.queryForMap(
                "SELECT title, version FROM tasks WHERE id = ?", taskA);
        assertThat(row.get("title")).isEqualTo("Alpha confidential task");
        assertThat(row.get("version")).isEqualTo(0);
    }

    @Test
    @DisplayName("Tenant B → DELETE tenant A's task → 404 and the row is not soft-deleted")
    void otherTenant_cannotDeleteTask() throws Exception {
        mockMvc.perform(delete("/tasks/{id}", taskA).header("Authorization", bearer(tokenB)))
                .andExpect(status().isNotFound());

        Object deletedAt = adminJdbc.queryForObject(
                "SELECT deleted_at FROM tasks WHERE id = ?", Object.class, taskA);
        assertThat(deletedAt).isNull();
    }

    @Test
    @DisplayName("Tenant B → create a task inside tenant A's project → 404, nothing inserted")
    void otherTenant_cannotCreateTaskInForeignProject() throws Exception {
        mockMvc.perform(post("/projects/{id}/tasks", projectA)
                        .header("Authorization", bearer(tokenB))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"planted\",\"priority\":\"LOW\"}"))
                .andExpect(status().isNotFound());

        Integer count = adminJdbc.queryForObject(
                "SELECT count(*) FROM tasks WHERE project_id = ?", Integer.class, projectA);
        assertThat(count).isEqualTo(1);
    }

    @Test
    @DisplayName("Assigning a task to a user from another tenant → 404")
    void assignee_mustBeMemberOfTenant() throws Exception {
        mockMvc.perform(post("/projects/{id}/tasks", projectA)
                        .header("Authorization", bearer(tokenA))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"for bob\",\"priority\":\"LOW\",\"assignee_id\":\"" + bob + "\"}"))
                .andExpect(status().isNotFound());
    }

    // ── Optimistic locking ───────────────────────────────────────────────────

    @Test
    @DisplayName("PATCH increments version; replaying the old version → 409")
    void staleVersion_returns409() throws Exception {
        String body = "{\"title\":\"edited\",\"version\":0}";
        mockMvc.perform(patch("/tasks/{id}", taskA).header("Authorization", bearer(tokenA))
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(1));

        mockMvc.perform(patch("/tasks/{id}", taskA).header("Authorization", bearer(tokenA))
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isConflict());
    }

    @Test
    @DisplayName("Race: two writers both pass the version check — the second write is rejected, not lost")
    void concurrentWriters_secondWriteRejected() {
        TenantContextHolder.setTenantId(tenantA);
        TransactionTemplate slowRequest = new TransactionTemplate(transactionManager);
        TransactionTemplate fastRequest = new TransactionTemplate(transactionManager);
        fastRequest.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);

        assertThatThrownBy(() -> slowRequest.executeWithoutResult(s -> {
            // Slow request reads the task (version 0)...
            taskRepository.findById(taskA).orElseThrow();
            // ...meanwhile a fast request updates and commits it (version 0 → 1)...
            fastRequest.executeWithoutResult(s2 -> taskService.updateTask(taskA,
                    new UpdateTaskRequest("fast writer", null, null, null, null, null, 0)));
            // ...then the slow request runs the same service call. Its Java check passes
            // (client sent 0, the copy it already loaded says 0) — only the database
            // version guard can catch this.
            taskService.updateTask(taskA,
                    new UpdateTaskRequest("slow writer", null, null, null, null, null, 0));
        })).isInstanceOf(ObjectOptimisticLockingFailureException.class);

        Map<String, Object> row = adminJdbc.queryForMap(
                "SELECT title, version FROM tasks WHERE id = ?", taskA);
        assertThat(row.get("title")).isEqualTo("fast writer");
        assertThat(row.get("version")).isEqualTo(1);
    }

    // ── Flows that run before a tenant is selected ───────────────────────────

    @Test
    @DisplayName("Login lists every tenant the user belongs to (memberships readable before a tenant is chosen)")
    void login_returnsAllMemberships() throws Exception {
        UUID carol = seedUser("carol@both.test", "Carol");
        seedMembership(tenantA, carol, TenantUserRole.MEMBER);
        seedMembership(tenantB, carol, TenantUserRole.VIEWER);

        mockMvc.perform(post("/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"carol@both.test\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tenants", hasSize(2)));
    }

    @Test
    @DisplayName("Switch tenant: allowed into a tenant you belong to, 403 into one you don't")
    void switchTenant_respectsMembership() throws Exception {
        UUID carol = seedUser("carol@both.test", "Carol");
        seedMembership(tenantA, carol, TenantUserRole.MEMBER);
        seedMembership(tenantB, carol, TenantUserRole.VIEWER);
        String carolInA = jwtService.generateAccessToken(carol, tenantA, TenantUserRole.MEMBER);

        mockMvc.perform(post("/auth/switch-tenant/{id}", tenantB).header("Authorization", bearer(carolInA)))
                .andExpect(status().isOk());

        mockMvc.perform(post("/auth/switch-tenant/{id}", tenantB).header("Authorization", bearer(tokenA)))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("API key authenticates and is scoped to its own tenant")
    void apiKey_isScopedToItsTenant() throws Exception {
        String rawKey = "tf_" + UUID.randomUUID().toString().replace("-", "");
        adminJdbc.update("INSERT INTO api_keys (id, tenant_id, key_hash, name) VALUES (?, ?, ?, ?)",
                UUID.randomUUID(), tenantB, TokenHashUtil.sha256(rawKey), "ci");

        mockMvc.perform(get("/projects").header("Authorization", "ApiKey " + rawKey))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].id", containsInAnyOrder(projectB.toString())));

        mockMvc.perform(get("/tasks/{id}", taskA).header("Authorization", "ApiKey " + rawKey))
                .andExpect(status().isNotFound());
    }

    // ── Fixtures (superuser connection — bypasses RLS) ────────────────────────

    private static String bearer(String token) {
        return "Bearer " + token;
    }

    private UUID seedTenant(String name, String slug) {
        UUID id = UUID.randomUUID();
        adminJdbc.update("INSERT INTO tenants (id, name, slug) VALUES (?, ?, ?)", id, name, slug);
        return id;
    }

    private UUID seedUser(String email, String fullName) {
        UUID id = UUID.randomUUID();
        adminJdbc.update("INSERT INTO users (id, email, password_hash, full_name) VALUES (?, ?, ?, ?)",
                id, email, passwordEncoder.encode(PASSWORD), fullName);
        return id;
    }

    private void seedMembership(UUID tenantId, UUID userId, TenantUserRole role) {
        adminJdbc.update(
                "INSERT INTO tenant_users (tenant_id, user_id, role) VALUES (?, ?, ?::tenant_user_role)",
                tenantId, userId, role.name());
    }

    private UUID seedProject(UUID tenantId, UUID createdBy, String name) {
        UUID id = UUID.randomUUID();
        adminJdbc.update("INSERT INTO projects (id, tenant_id, name, created_by) VALUES (?, ?, ?, ?)",
                id, tenantId, name, createdBy);
        return id;
    }

    private UUID seedTask(UUID tenantId, UUID projectId, String title) {
        UUID id = UUID.randomUUID();
        adminJdbc.update("INSERT INTO tasks (id, tenant_id, project_id, title, status, priority) "
                        + "VALUES (?, ?, ?, ?, 'BACKLOG'::task_status, 'MEDIUM'::task_priority)",
                id, tenantId, projectId, title);
        return id;
    }
}
