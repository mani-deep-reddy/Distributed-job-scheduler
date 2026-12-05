package com.distributedjobscheduler.api.error;

import com.distributedjobscheduler.application.exception.CancelConflictException;
import com.distributedjobscheduler.application.exception.DependencyNotSatisfiedException;
import com.distributedjobscheduler.application.exception.IdempotencyConflictException;
import com.distributedjobscheduler.application.exception.InvalidCursorException;
import com.distributedjobscheduler.application.exception.InvalidJobRequestException;
import com.distributedjobscheduler.application.exception.JobNotFoundException;
import com.distributedjobscheduler.application.exception.RateLimitExceededException;
import com.distributedjobscheduler.application.exception.ReplayNotAllowedException;
import com.distributedjobscheduler.application.exception.RunNotFoundException;
import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.AuthenticationCredentialsNotFoundException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

/**
 * One RFC 9457 mapping table for API failures.
 *
 * <p>Each handler sets a stable {@code code} property so clients can branch on a
 * contract value instead of parsing human-readable detail text.
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ProblemDetail> handleValidation(
            MethodArgumentNotValidException exception,
            HttpServletRequest request) {

        Map<String, String> errors = new LinkedHashMap<>();
        for (FieldError fieldError : exception.getBindingResult().getFieldErrors()) {
            errors.putIfAbsent(fieldError.getField(), fieldError.getDefaultMessage());
        }
        ProblemDetail problem = problem(
                HttpStatus.BAD_REQUEST,
                "Validation failed",
                "One or more request fields are invalid",
                "VALIDATION_FAILED",
                request);
        problem.setProperty("errors", errors);
        return response(problem, HttpStatus.BAD_REQUEST);
    }

    @ExceptionHandler(MissingRequestHeaderException.class)
    public ResponseEntity<ProblemDetail> handleMissingHeader(
            MissingRequestHeaderException exception,
            HttpServletRequest request) {
        return response(problem(
                HttpStatus.BAD_REQUEST,
                "Missing header",
                "Required header '" + exception.getHeaderName() + "' is missing",
                "MISSING_HEADER",
                request), HttpStatus.BAD_REQUEST);
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ProblemDetail> handleMalformedJson(
            HttpMessageNotReadableException exception,
            HttpServletRequest request) {
        return response(problem(
                HttpStatus.BAD_REQUEST,
                "Malformed request",
                "Request body is not valid JSON or contains an invalid value",
                "MALFORMED_JSON",
                request), HttpStatus.BAD_REQUEST);
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ProblemDetail> handleTypeMismatch(
            MethodArgumentTypeMismatchException exception,
            HttpServletRequest request) {
        return response(problem(
                HttpStatus.BAD_REQUEST,
                "Invalid parameter",
                "Parameter '" + exception.getName() + "' has an invalid value",
                "INVALID_PARAMETER",
                request), HttpStatus.BAD_REQUEST);
    }

    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<ProblemDetail> handleNoResource(
            NoResourceFoundException exception,
            HttpServletRequest request) {
        return response(problem(
                HttpStatus.NOT_FOUND,
                "Not found",
                "No resource exists at this path",
                "NOT_FOUND",
                request), HttpStatus.NOT_FOUND);
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<ProblemDetail> handleMethodNotSupported(
            HttpRequestMethodNotSupportedException exception,
            HttpServletRequest request) {
        return response(problem(
                HttpStatus.METHOD_NOT_ALLOWED,
                "Method not allowed",
                exception.getMessage(),
                "METHOD_NOT_ALLOWED",
                request), HttpStatus.METHOD_NOT_ALLOWED);
    }

    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    public ResponseEntity<ProblemDetail> handleUnsupportedMediaType(
            HttpMediaTypeNotSupportedException exception,
            HttpServletRequest request) {
        return response(problem(
                HttpStatus.UNSUPPORTED_MEDIA_TYPE,
                "Unsupported media type",
                exception.getMessage(),
                "UNSUPPORTED_MEDIA_TYPE",
                request), HttpStatus.UNSUPPORTED_MEDIA_TYPE);
    }

    @ExceptionHandler(InvalidJobRequestException.class)
    public ResponseEntity<ProblemDetail> handleInvalidJobRequest(
            InvalidJobRequestException exception,
            HttpServletRequest request) {
        return response(problem(
                HttpStatus.BAD_REQUEST,
                "Invalid job request",
                exception.getMessage(),
                exception.code(),
                request), HttpStatus.BAD_REQUEST);
    }

    @ExceptionHandler(InvalidCursorException.class)
    public ResponseEntity<ProblemDetail> handleInvalidCursor(
            InvalidCursorException exception,
            HttpServletRequest request) {
        return response(problem(
                HttpStatus.BAD_REQUEST,
                "Invalid cursor",
                exception.getMessage(),
                "INVALID_CURSOR",
                request), HttpStatus.BAD_REQUEST);
    }

    @ExceptionHandler(JobNotFoundException.class)
    public ResponseEntity<ProblemDetail> handleJobNotFound(
            JobNotFoundException exception,
            HttpServletRequest request) {
        ProblemDetail problem = problem(
                HttpStatus.NOT_FOUND,
                "Job not found",
                exception.getMessage(),
                "JOB_NOT_FOUND",
                request);
        problem.setProperty("jobId", exception.jobId());
        return response(problem, HttpStatus.NOT_FOUND);
    }

    @ExceptionHandler(AccessDeniedException.class)
    public ResponseEntity<ProblemDetail> handleAccessDenied(
            AccessDeniedException exception,
            HttpServletRequest request) {
        return response(problem(
                HttpStatus.FORBIDDEN,
                "Forbidden",
                "Access denied",
                "FORBIDDEN",
                request), HttpStatus.FORBIDDEN);
    }

    @ExceptionHandler(RunNotFoundException.class)
    public ResponseEntity<ProblemDetail> handleRunNotFound(
            RunNotFoundException exception,
            HttpServletRequest request) {
        ProblemDetail problem = problem(
                HttpStatus.NOT_FOUND,
                "Run not found",
                exception.getMessage(),
                "RUN_NOT_FOUND",
                request);
        problem.setProperty("runId", exception.runId());
        return response(problem, HttpStatus.NOT_FOUND);
    }

    @ExceptionHandler(ReplayNotAllowedException.class)
    public ResponseEntity<ProblemDetail> handleReplayNotAllowed(
            ReplayNotAllowedException exception,
            HttpServletRequest request) {
        ProblemDetail problem = problem(
                HttpStatus.CONFLICT,
                "Replay not allowed",
                exception.getMessage(),
                exception.code(),
                request);
        problem.setProperty("runId", exception.runId());
        return response(problem, HttpStatus.CONFLICT);
    }

    @ExceptionHandler(AuthenticationCredentialsNotFoundException.class)
    public ResponseEntity<ProblemDetail> handleUnauthenticated(
            AuthenticationCredentialsNotFoundException exception,
            HttpServletRequest request) {
        return response(problem(
                HttpStatus.UNAUTHORIZED,
                "Unauthorized",
                "Authentication is required",
                "UNAUTHORIZED",
                request), HttpStatus.UNAUTHORIZED);
    }

    @ExceptionHandler(IdempotencyConflictException.class)
    public ResponseEntity<ProblemDetail> handleIdempotencyConflict(
            IdempotencyConflictException exception,
            HttpServletRequest request) {
        return response(problem(
                HttpStatus.CONFLICT,
                "Idempotency conflict",
                exception.getMessage(),
                "IDEMPOTENCY_CONFLICT",
                request), HttpStatus.CONFLICT);
    }

    @ExceptionHandler(CancelConflictException.class)
    public ResponseEntity<ProblemDetail> handleCancelConflict(
            CancelConflictException exception,
            HttpServletRequest request) {
        ProblemDetail problem = problem(
                HttpStatus.CONFLICT,
                "Cancellation conflict",
                exception.getMessage(),
                "CASCADE_REQUIRED",
                request);
        problem.setProperty("upstreamJobIds", exception.upstreamJobIds());
        return response(problem, HttpStatus.CONFLICT);
    }

    @ExceptionHandler(DependencyNotSatisfiedException.class)
    public ResponseEntity<ProblemDetail> handleDependencyNotSatisfied(
            DependencyNotSatisfiedException exception,
            HttpServletRequest request) {
        ProblemDetail problem = problem(
                HttpStatus.CONFLICT,
                "Dependencies not satisfied",
                exception.getMessage(),
                "DEPENDENCIES_NOT_SATISFIED",
                request);
        problem.setProperty("upstreamJobIds", exception.upstreamJobIds());
        return response(problem, HttpStatus.CONFLICT);
    }

    @ExceptionHandler({IllegalStateException.class, IllegalArgumentException.class})
    public ResponseEntity<ProblemDetail> handleStateConflict(
            RuntimeException exception,
            HttpServletRequest request) {
        // Domain guards use these exceptions for illegal transitions and bad
        // command state; the LLD maps them to 409 rather than 400/500.
        return response(problem(
                HttpStatus.CONFLICT,
                "Conflict",
                exception.getMessage(),
                "CONFLICT",
                request), HttpStatus.CONFLICT);
    }

    @ExceptionHandler(DataIntegrityViolationException.class)
    public ResponseEntity<ProblemDetail> handleDataIntegrityViolation(
            DataIntegrityViolationException exception,
            HttpServletRequest request) {
        // Keep schema/constraint details server-side; the client only needs a
        // stable conflict code without internal table information.
        log.warn("Data integrity violation: {}", exception.getMostSpecificCause().getMessage());
        return response(problem(
                HttpStatus.CONFLICT,
                "Data conflict",
                "Request conflicts with existing data",
                "DATA_CONFLICT",
                request), HttpStatus.CONFLICT);
    }

    @ExceptionHandler(RateLimitExceededException.class)
    public ResponseEntity<ProblemDetail> handleRateLimit(
            RateLimitExceededException exception,
            HttpServletRequest request) {
        ProblemDetail problem = problem(
                HttpStatus.TOO_MANY_REQUESTS,
                "Rate limit exceeded",
                exception.getMessage(),
                "RATE_LIMITED",
                request);
        // Expose the rejected bucket so clients/operators can distinguish a tenant
        // limit from a cluster-wide ingestion limit.
        problem.setProperty("scope", exception.scope());
        problem.setProperty("retryAfterSeconds", exception.retryAfterSeconds());

        // 429 must advertise how long the caller should wait before retrying.
        HttpHeaders headers = new HttpHeaders();
        headers.set(HttpHeaders.RETRY_AFTER, Long.toString(exception.retryAfterSeconds()));
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                .headers(headers)
                .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(problem);
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ProblemDetail> handleUnexpected(
            Exception exception,
            HttpServletRequest request) {
        // Last resort: log with the stack trace, but never expose internals to
        // callers. All handled 4xx paths above keep the ProblemDetail contract.
        log.error("Unhandled request failure", exception);
        return response(problem(
                HttpStatus.INTERNAL_SERVER_ERROR,
                "Internal server error",
                "An unexpected error occurred",
                "INTERNAL_ERROR",
                request), HttpStatus.INTERNAL_SERVER_ERROR);
    }

    private ProblemDetail problem(
            HttpStatusCode status,
            String title,
            String detail,
            String code,
            HttpServletRequest request) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setTitle(title);
        problem.setInstance(URI.create(request.getRequestURI()));
        problem.setProperty("code", code);
        return problem;
    }

    private ResponseEntity<ProblemDetail> response(
            ProblemDetail problem,
            HttpStatus status) {
        return ResponseEntity.status(status)
                .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(problem);
    }
}
