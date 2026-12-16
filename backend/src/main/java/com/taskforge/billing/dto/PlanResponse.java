package com.taskforge.billing.dto;

import com.taskforge.billing.entity.Plan;

import java.util.UUID;

/** A plan as shown on the pricing page (GET /billing/plans). */
public record PlanResponse(
        UUID id,
        String name,
        int maxSeats,
        int maxProjects,
        int maxStorageMb,
        int maxApiCallsMonth,
        int priceCents
) {
    public static PlanResponse from(Plan plan) {
        return new PlanResponse(plan.getId(), plan.getName(), plan.getMaxSeats(), plan.getMaxProjects(),
                plan.getMaxStorageMb(), plan.getMaxApiCallsMonth(), plan.getPriceCents());
    }
}
