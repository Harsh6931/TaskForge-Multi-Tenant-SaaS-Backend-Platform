package com.taskforge.common.exception;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.net.URI;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * GlobalExceptionHandler — centralised HTTP error translation for all controllers.
 *
 * <p><b>Why @RestControllerAdvice?</b>
 * Without this, uncaught exceptions result in Spring Boot's default whitelabel error page
 * or a generic 500. This handler catches specific exception types and returns structured
 * JSON error responses, matching the API contract's error shape.
 *
 * <p><b>RFC 7807 Problem Detail:</b>
 * We use Spring 6's built-in {@link ProblemDetail} instead of a custom error DTO.
 * It provides a standard JSON structure:
 * <pre>
 * {
 *   "type":   "about:blank",
 *   "title":  "Conflict",
 *   "status": 409,
 *   "detail": "Email address is already registered: bob@example.com"
 * }
 * </pre>
 *
 * <p><b>Logging strategy:</b>
 * Business errors (4xx) are logged at WARN — they're expected and actionable.
 * Unexpected errors (5xx) would be logged at ERROR — not handled here; let them bubble.
 */
@RestControllerAdvice
@Slf4j
public class GlobalExceptionHandler {

    private static final PropertyNamingStrategies.NamingBase SNAKE_CASE =
            (PropertyNamingStrategies.NamingBase) PropertyNamingStrategies.SNAKE_CASE;

    // ── 409 Conflict ──────────────────────────────────────────────────────────

    @ExceptionHandler(EmailAlreadyExistsException.class)
    public ProblemDetail handleEmailAlreadyExists(EmailAlreadyExistsException ex) {
        log.warn("Signup conflict: {}", ex.getMessage());
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, ex.getMessage());
        problem.setTitle("Email Already Registered");
        problem.setType(URI.create("about:blank"));
        return problem;
    }

    // ── 401 Unauthorized ──────────────────────────────────────────────────────

    @ExceptionHandler(InvalidCredentialsException.class)
    public ProblemDetail handleInvalidCredentials(InvalidCredentialsException ex) {
        log.warn("Authentication failed: {}", ex.getMessage());
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.UNAUTHORIZED, ex.getMessage());
        problem.setTitle("Authentication Failed");
        problem.setType(URI.create("about:blank"));
        return problem;
    }

    @ExceptionHandler(InvalidTokenException.class)
    public ProblemDetail handleInvalidToken(InvalidTokenException ex) {
        log.warn("Token validation failed: {}", ex.getMessage());
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.UNAUTHORIZED, ex.getMessage());
        problem.setTitle("Invalid Token");
        problem.setType(URI.create("about:blank"));
        return problem;
    }

    // ── 404 Not Found ──────────────────────────────────────────────────────────

    @ExceptionHandler(ResourceNotFoundException.class)
    public ProblemDetail handleResourceNotFound(ResourceNotFoundException ex) {
        log.warn("Resource not found: {}", ex.getMessage());
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, ex.getMessage());
        problem.setTitle("Resource Not Found");
        problem.setType(URI.create("about:blank"));
        return problem;
    }

    // ── Phase 4: billing ───────────────────────────────────────────────────────

    /**
     * 402 Payment Required — the request is valid but the tenant's plan doesn't allow it.
     * The extra properties let a client show "3 of 3 projects used — upgrade" and send
     * the user straight to checkout without hard-coding anything.
     */
    @ExceptionHandler(PlanLimitExceededException.class)
    public ProblemDetail handlePlanLimitExceeded(PlanLimitExceededException ex) {
        log.info("Plan limit exceeded: {}", ex.getMessage());
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.PAYMENT_REQUIRED, ex.getMessage());
        problem.setTitle("Plan Limit Exceeded");
        problem.setType(URI.create("about:blank"));
        problem.setProperty("limit_type", ex.getLimitType());
        problem.setProperty("current", ex.getCurrent());
        problem.setProperty("maximum", ex.getMaximum());
        problem.setProperty("upgrade_url", "/billing/checkout-session");
        return problem;
    }

    @ExceptionHandler(InvalidStripeSignatureException.class)
    public ProblemDetail handleInvalidStripeSignature(InvalidStripeSignatureException ex) {
        log.warn("Rejected webhook: {}", ex.getMessage());
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, ex.getMessage());
        problem.setTitle("Invalid Webhook Signature");
        problem.setType(URI.create("about:blank"));
        return problem;
    }

    @ExceptionHandler(InvalidCheckoutRequestException.class)
    public ProblemDetail handleInvalidCheckout(InvalidCheckoutRequestException ex) {
        log.warn("Checkout refused: {}", ex.getMessage());
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, ex.getMessage());
        problem.setTitle("Checkout Not Allowed");
        problem.setType(URI.create("about:blank"));
        return problem;
    }

    @ExceptionHandler(PaymentProviderException.class)
    public ProblemDetail handlePaymentProvider(PaymentProviderException ex) {
        log.error("Payment provider error: {}", ex.getMessage(), ex);
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_GATEWAY,
                "The payment provider could not process the request. Please try again later.");
        problem.setTitle("Payment Provider Error");
        problem.setType(URI.create("about:blank"));
        return problem;
    }

    @ExceptionHandler(ResourceConflictException.class)
    public ProblemDetail handleResourceConflict(ResourceConflictException ex) {
        log.warn("Conflict: {}", ex.getMessage());
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, ex.getMessage());
        problem.setTitle("Resource Already Exists");
        problem.setType(URI.create("about:blank"));
        return problem;
    }

    // ── 409 Conflict — Optimistic Lock ─────────────────────────────────────────

    @ExceptionHandler(OptimisticLockConflictException.class)
    public ProblemDetail handleOptimisticLock(OptimisticLockConflictException ex) {
        log.warn("Optimistic lock conflict: {}", ex.getMessage());
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, ex.getMessage());
        problem.setTitle("Concurrent Modification Conflict");
        problem.setType(URI.create("about:blank"));
        problem.setProperty("hint", "Fetch the latest task version and retry the request.");
        return problem;
    }

    /**
     * Raised by Hibernate's {@code @Version} check when another transaction committed a
     * change to the same row between our read and our write (a true race, which the
     * explicit version comparison in the service cannot catch).
     */
    @ExceptionHandler(ObjectOptimisticLockingFailureException.class)
    public ProblemDetail handleConcurrentWrite(ObjectOptimisticLockingFailureException ex) {
        log.warn("Concurrent write lost the version race: {}", ex.getMessage());
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT,
                "The resource was modified by another request while this one was in progress.");
        problem.setTitle("Concurrent Modification Conflict");
        problem.setType(URI.create("about:blank"));
        problem.setProperty("hint", "Fetch the latest task version and retry the request.");
        return problem;
    }

    // ── 422 Unprocessable Entity — Invalid Status Transition ───────────────────

    @ExceptionHandler(InvalidStatusTransitionException.class)
    public ProblemDetail handleInvalidStatusTransition(InvalidStatusTransitionException ex) {
        log.warn("Invalid status transition: {}", ex.getMessage());
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(
                HttpStatus.UNPROCESSABLE_ENTITY, ex.getMessage());
        problem.setTitle("Invalid Status Transition");
        problem.setType(URI.create("about:blank"));
        return problem;
    }

    // ── 403 Forbidden ─────────────────────────────────────────────────────────

    @ExceptionHandler(TenantAccessDeniedException.class)
    public ProblemDetail handleTenantAccessDenied(TenantAccessDeniedException ex) {
        log.warn("Tenant access denied: {}", ex.getMessage());
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.FORBIDDEN, ex.getMessage());
        problem.setTitle("Access Denied");
        problem.setType(URI.create("about:blank"));
        return problem;
    }

    @ExceptionHandler(CommentAccessDeniedException.class)
    public ProblemDetail handleCommentAccessDenied(CommentAccessDeniedException ex) {
        log.warn("Comment access denied: {}", ex.getMessage());
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.FORBIDDEN, ex.getMessage());
        problem.setTitle("Comment Access Denied");
        problem.setType(URI.create("about:blank"));
        return problem;
    }

    // ── 400 Bad Request — Bean Validation failures ────────────────────────────

    /**
     * Handles @Valid failures on @RequestBody — converts the list of field errors
     * into a structured map so the client knows exactly which fields are invalid.
     *
     * <p>Response body example:
     * <pre>
     * {
     *   "type":   "about:blank",
     *   "title":  "Validation Failed",
     *   "status": 400,
     *   "detail": "Request contains invalid fields",
     *   "errors": {
     *     "email":    "Must be a valid email address",
     *     "password": "Password must be at least 8 characters"
     *   }
     * }
     * </pre>
     */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ProblemDetail handleValidationErrors(MethodArgumentNotValidException ex) {
        Map<String, String> errors = ex.getBindingResult().getFieldErrors().stream()
                .collect(Collectors.toMap(
                        // Report the field as the client sent it (snake_case), not the Java name.
                        fe -> SNAKE_CASE.translate(fe.getField()),
                        fe -> fe.getDefaultMessage() != null ? fe.getDefaultMessage() : "Invalid value",
                        // If multiple violations on same field, concatenate messages
                        (existing, replacement) -> existing + "; " + replacement
                ));

        log.warn("Validation failed: {}", errors);

        ProblemDetail problem = ProblemDetail.forStatusAndDetail(
                HttpStatus.BAD_REQUEST, "Request contains invalid fields");
        problem.setTitle("Validation Failed");
        problem.setType(URI.create("about:blank"));
        problem.setProperty("errors", errors);
        return problem;
    }
}
