package com.taskforge.tenant.dto;

import com.taskforge.user.entity.TenantUserRole;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

/** POST /tenants/members — add an already-registered user to the current workspace. */
public record AddMemberRequest(
        @NotBlank(message = "email is required") @Email(message = "email must be valid") String email,
        @NotNull(message = "role is required") TenantUserRole role
) {}
