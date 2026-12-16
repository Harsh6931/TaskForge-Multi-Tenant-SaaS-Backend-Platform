package com.taskforge;

import org.testcontainers.containers.PostgreSQLContainer;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;

/**
 * JVM-scoped PostgreSQL container shared by every integration test class.
 *
 * <p>We start the container manually in a static block instead of using
 * {@code @Container} because JUnit 5 stops {@code @Container} instances when each
 * test <em>class</em> finishes. With two integration classes
 * ({@link TaskForgeApplicationTests}, {@link TenantIsolationIntegrationTest}),
 * the first class's teardown killed the container while the second class's Spring
 * context still pointed at the old JDBC URL — causing {@code Connection refused}.
 *
 * <p><b>Two database users, mirroring production:</b>
 * <ul>
 *   <li>{@code taskforge} — the container's bootstrap SUPERUSER. Runs Flyway and test
 *       cleanup. Superusers bypass RLS, so it is never used by the application.</li>
 *   <li>{@code taskforge_app} — created here with LOGIN (as infra/init-db.sql does for
 *       docker-compose). The Spring DataSource connects as this role, so every
 *       repository call in a test is subject to the same RLS policies as production.
 *       Its table grants come from the V10 migration.</li>
 * </ul>
 *
 * <p>The container stays up until the Surefire JVM exits; Ryuk reaps it afterward.
 */
public final class PostgresTestContainer {

    public static final String APP_USER     = "taskforge_app";
    public static final String APP_PASSWORD = "taskforge_app";

    private static final PostgreSQLContainer<?> INSTANCE =
            new PostgreSQLContainer<>("pgvector/pgvector:pg16")
                    .withDatabaseName("taskforge_test")
                    .withUsername("taskforge")
                    .withPassword("taskforge");

    static {
        INSTANCE.start();
        createAppRole();
    }

    private PostgresTestContainer() {
    }

    public static PostgreSQLContainer<?> getInstance() {
        return INSTANCE;
    }

    private static void createAppRole() {
        try (Connection c = DriverManager.getConnection(
                INSTANCE.getJdbcUrl(), INSTANCE.getUsername(), INSTANCE.getPassword());
             Statement s = c.createStatement()) {
            s.execute("CREATE ROLE " + APP_USER
                    + " LOGIN NOSUPERUSER NOBYPASSRLS PASSWORD '" + APP_PASSWORD + "'");
        } catch (SQLException e) {
            throw new IllegalStateException("Could not create the application DB role", e);
        }
    }
}
