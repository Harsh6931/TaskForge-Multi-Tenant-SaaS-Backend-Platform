package com.taskforge.tenant.dto;

import com.taskforge.user.entity.TenantUserRole;

import java.util.UUID;

public record MemberResponse(UUID userId, String email, String fullName, TenantUserRole role) {}
