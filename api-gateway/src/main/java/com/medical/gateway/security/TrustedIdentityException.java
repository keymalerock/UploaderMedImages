package com.medical.gateway.security;

import org.springframework.http.HttpStatus;

public final class TrustedIdentityException extends RuntimeException {

    private final HttpStatus status;

    public TrustedIdentityException(HttpStatus status, String message) {
        super(message);
        this.status = status;
    }

    public HttpStatus getStatus() {
        return status;
    }
}
