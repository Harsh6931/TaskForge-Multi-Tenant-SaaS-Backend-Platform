package com.taskforge.common.exception;

import lombok.Getter;

/**
 * Thrown by {@link com.taskforge.billing.UsageGuard} when an action would take the
 * tenant past a limit of its plan. Mapped to <b>402 Payment Required</b>: the request
 * is valid, but the tenant must upgrade before it can succeed.
 */
@Getter
public class PlanLimitExceededException extends RuntimeException {

    /** Which limit was hit: "projects", "seats" or "api_calls". */
    private final String limitType;
    private final long current;
    private final long maximum;

    public PlanLimitExceededException(String limitType, long current, long maximum) {
        super(String.format(
                "Plan limit exceeded for '%s': current=%d, maximum=%d. Upgrade your plan to increase this limit.",
                limitType, current, maximum));
        this.limitType = limitType;
        this.current = current;
        this.maximum = maximum;
    }
}
