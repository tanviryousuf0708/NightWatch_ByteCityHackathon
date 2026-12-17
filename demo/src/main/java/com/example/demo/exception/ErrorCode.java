package com.example.demo.exception;

import org.springframework.http.HttpStatus;

public enum ErrorCode {
    MALFORMED_JSON(HttpStatus.BAD_REQUEST),
    MISSING_FIELD(HttpStatus.BAD_REQUEST),
    INVALID_FIELD(HttpStatus.BAD_REQUEST),
    UNKNOWN_TYPE(HttpStatus.BAD_REQUEST),
    UNKNOWN_SESSION(HttpStatus.BAD_REQUEST),
    UNKNOWN_ACCOUNT(HttpStatus.BAD_REQUEST),
    PAYLOAD_MISMATCH(HttpStatus.CONFLICT),
    STALE_SEQ(HttpStatus.CONFLICT),
    COMPILATION_FAILED(HttpStatus.UNPROCESSABLE_ENTITY);

    private final HttpStatus status;

    ErrorCode(HttpStatus status) {
        this.status = status;
    }

    public HttpStatus getStatus() {
        return status;
    }
}
