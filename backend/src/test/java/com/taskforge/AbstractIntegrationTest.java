package com.taskforge;

import com.taskforge.tenant.TenantContextHolder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * AbstractIntegrationTest — Base class for all Spring Boot integration tests.
 *
 * <p><b>Why Testcontainers?</b>
 * Testcontainers spins up a real {@code pgvector/pgvector:pg16} Docker container —
 * the same image used in docker-compose.yml — so that our Flyway migrations (including
 * the V7/V10 RLS policies) run in an environment identical to production. An in-memory
 * database (H2) cannot test RLS, session variables, or pgvector.
 *
 * <p><b>Container lifecycle:</b>
 * A single JVM-scoped container lives in {@link PostgresTestContainer} so multiple
 * integration test classes can boot separate Spring contexts without stopping Postgres
 * between classes.
 *
 * <p><b>Two connections, like production:</b>
 * <ul>
 *   <li>The Spring DataSource (and the autowired {@link #jdbcTemplate}) connects as the
 *       non-superuser {@code taskforge_app} role, so RLS applies to every application
 *       query in a test — no {@code SET ROLE} tricks needed.</li>
 *   <li>Flyway and {@link #adminJdbc} connect as the {@code taskforge} superuser, which
 *       bypasses RLS. Use {@code adminJdbc} only to seed fixtures and to inspect raw rows
 *       when asserting that a blocked write really changed nothing.</li>
 * </ul>
 */
@SpringBootTest
@ActiveProfiles("test")
public abstract class AbstractIntegrationTest {

    /** Superuser connection — bypasses RLS. For fixtures and raw assertions only. */
    protected static final JdbcTemplate adminJdbc;

    static {
        var postgres = PostgresTestContainer.getInstance();
        adminJdbc = new JdbcTemplate(new DriverManagerDataSource(
                postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword()));
    }

    /**
     * Injects the container's runtime JDBC URL (with dynamic port) into the
     * Spring context before it initialises the DataSource.
     */
    @DynamicPropertySource
    static void overrideDataSourceProps(DynamicPropertyRegistry registry) {
        var postgres = PostgresTestContainer.getInstance();
        registry.add("spring.datasource.url",      postgres::getJdbcUrl);
        registry.add("spring.datasource.username", () -> PostgresTestContainer.APP_USER);
        registry.add("spring.datasource.password", () -> PostgresTestContainer.APP_PASSWORD);
        registry.add("spring.flyway.user",         postgres::getUsername);
        registry.add("spring.flyway.password",     postgres::getPassword);
    }

    /** Application-role connection — subject to RLS. */
    @Autowired
    protected JdbcTemplate jdbcTemplate;

    /**
     * Cleans test data before each test without disrupting the Flyway schema history
     * or global reference data (plans).
     *
     * <p>Runs as the superuser: the app role deliberately has no TRUNCATE privilege.
     * TRUNCATE is not subject to RLS. CASCADE handles dependent rows.
     *
     * <p><b>Why not @Transactional on the test?</b>
     * Session variables are scoped to a transaction. If the entire test ran in one
     * transaction, switching tenant context mid-test would require save-points.
     * Instead, we run real commits and clean up between tests.
     */
    @BeforeEach
    void cleanDatabase() {
        TenantContextHolder.clear();
        adminJdbc.execute("TRUNCATE TABLE task_embeddings CASCADE");
        adminJdbc.execute("TRUNCATE TABLE notifications CASCADE");
        adminJdbc.execute("TRUNCATE TABLE api_keys CASCADE");
        adminJdbc.execute("TRUNCATE TABLE audit_logs CASCADE");
        adminJdbc.execute("TRUNCATE TABLE usage_records CASCADE");
        adminJdbc.execute("TRUNCATE TABLE subscriptions CASCADE");
        adminJdbc.execute("TRUNCATE TABLE processed_stripe_events CASCADE");
        adminJdbc.execute("TRUNCATE TABLE task_labels CASCADE");
        adminJdbc.execute("TRUNCATE TABLE comments CASCADE");
        adminJdbc.execute("TRUNCATE TABLE tasks CASCADE");
        adminJdbc.execute("TRUNCATE TABLE labels CASCADE");
        adminJdbc.execute("TRUNCATE TABLE projects CASCADE");
        adminJdbc.execute("TRUNCATE TABLE tenant_users CASCADE");
        adminJdbc.execute("TRUNCATE TABLE refresh_tokens CASCADE");
        adminJdbc.execute("TRUNCATE TABLE users CASCADE");
        adminJdbc.execute("TRUNCATE TABLE tenants CASCADE");
    }

    /** Tests that set the context directly must not leak it into the next test. */
    @AfterEach
    void clearTenantContext() {
        TenantContextHolder.clear();
    }
}
