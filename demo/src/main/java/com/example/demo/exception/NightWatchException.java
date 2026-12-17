package com.example.demo.exception;

public class NightWatchException extends RuntimeException {
    private final ErrorCode errorCode;

    public NightWatchException(ErrorCode errorCode) {
        super(errorCode.name());
        this.errorCode = errorCode;
    }

    public NightWatchException(ErrorCode errorCode, String detail) {
        super(errorCode.name() + ": " + detail);
        this.errorCode = errorCode;
    }

    public ErrorCode getErrorCode() {
        return errorCode;
    }
}
