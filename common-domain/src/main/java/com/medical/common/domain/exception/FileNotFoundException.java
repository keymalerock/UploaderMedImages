package com.medical.common.domain.exception;

public final class FileNotFoundException extends DomainException {

    public FileNotFoundException(String fileId) {
        super("File not found: " + fileId);
    }
}
