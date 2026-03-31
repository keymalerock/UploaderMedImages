package com.medical.common.domain.exception;

public sealed abstract class DomainException extends RuntimeException
        permits FileNotFoundException, FileValidationException, TenantAccessDeniedException,
        StorageCapacityExceededException, PacsException {

    protected DomainException(String message) {
        super(message);
    }

    protected DomainException(String message, Throwable cause) {
        super(message, cause);
    }

    @Override
    public synchronized Throwable fillInStackTrace() {
        return this;
    }
}
