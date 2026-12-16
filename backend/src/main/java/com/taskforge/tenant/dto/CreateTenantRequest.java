package com.taskforge.tenant.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** POST /tenants — create a new workspace. */
public record CreateTenantRequest(
        @NotBlank(message = "name is required")
        @Size(max = 255, message = "name must not exceed 255 characters")
        String name,

        @NotBlank(message = "slug is required")
        @Size(max = 63, message = "slug must not exceed 63 characters")
        @Pattern(regexp = "^[a-z0-9]+(-[a-z0-9]+)*$",
                 message = "slug may contain only lowercase letters, digits and single hyphens")
        String slug
) {}
