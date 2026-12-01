package com.ndai.staff.common;

import org.springframework.http.HttpStatus;

/** A business error with a stable code the web app can switch on (e.g. LEAVE_OVERLAP). */
public class ApiException extends RuntimeException {

    private final HttpStatus status;
    private final String code;

    public ApiException(HttpStatus status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }

    public static ApiException notFound(String what) {
        return new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", what + " not found");
    }

    public static ApiException forbidden() {
        return new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "You can't do that");
    }

    public static ApiException selfAction() {
        return new ApiException(HttpStatus.FORBIDDEN, "SELF_ACTION_FORBIDDEN", "You can't act on your own record");
    }

    public static ApiException conflict(String code, String message) {
        return new ApiException(HttpStatus.CONFLICT, code, message);
    }

    public static ApiException unprocessable(String code, String message) {
        return new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, code, message);
    }

    public static ApiException badRequest(String message) {
        return new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", message);
    }

    private Long retryAfterSeconds;
    private Object details;

    public ApiException withRetryAfter(long seconds) {
        this.retryAfterSeconds = seconds;
        return this;
    }

    /** Extra data for the client, e.g. the exceptions left when closing a month. */
    public ApiException withDetails(Object details) {
        this.details = details;
        return this;
    }

    public Long retryAfterSeconds() {
        return retryAfterSeconds;
    }

    public Object details() {
        return details;
    }

    public HttpStatus status() {
        return status;
    }

    public String code() {
        return code;
    }
}
