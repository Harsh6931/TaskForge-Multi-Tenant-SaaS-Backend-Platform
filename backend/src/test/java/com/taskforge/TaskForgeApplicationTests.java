package com.taskforge;

import org.junit.jupiter.api.Test;

/**
 * Smoke test — verifies the Spring context starts without errors.
 *
 * <p>Extends {@link AbstractIntegrationTest} which provides a Testcontainers
 * PostgreSQL container and injects its JDBC URL via {@code @DynamicPropertySource}.
 * Without this, the test falls back to the placeholder {@code application-test.yml}
 * URL (localhost:5432), which requires a manually running database.
 */
class TaskForgeApplicationTests extends AbstractIntegrationTest {

    @Test
    void contextLoads() {
        // Smoke test — verifies the Spring context starts without errors
    }
}
