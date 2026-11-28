package com.example.backend.exception;

import org.springframework.http.HttpStatus;

/** OSRM failure with a stable diagnostic code and retry policy. */
public class OsrmOperationalException extends ApiException {
    private final String code;
    private final boolean retryable;

    public OsrmOperationalException(String code, HttpStatus status, String message, boolean retryable) {
        super(status, message);
        this.code = code;
        this.retryable = retryable;
    }

    public String getCode() { return code; }
    public boolean isRetryable() { return retryable; }
}
