package com.taskforge.common.exception;

/** The resource already exists (duplicate tenant slug, user already a member). 409. */
public class ResourceConflictException extends RuntimeException {
    public ResourceConflictException(String message) {
        super(message);
    }
}
