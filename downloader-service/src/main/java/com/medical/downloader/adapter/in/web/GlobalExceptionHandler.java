package com.medical.downloader.adapter.in.web;

import com.medical.downloader.adapter.in.web.dto.ErrorResponse;
import com.medical.common.domain.exception.DomainException;
import com.medical.common.domain.exception.FileNotFoundException;
import com.medical.common.domain.exception.FileValidationException;
import com.medical.common.domain.exception.PacsException;
import com.medical.common.domain.exception.StorageCapacityExceededException;
import com.medical.common.domain.exception.TenantAccessDeniedException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.server.ServerWebExchange;

@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(DomainException.class)
    public ResponseEntity<ErrorResponse> handleDomainException(DomainException ex, ServerWebExchange exchange) {
        String path = exchange.getRequest().getPath().value();

        return switch (ex) {
            case FileNotFoundException e -> {
                log.warn("File not found: {}", e.getMessage());
                yield ResponseEntity.status(HttpStatus.NOT_FOUND)
                        .body(ErrorResponse.of(404, "Not Found", e.getMessage(), path));
            }
            case TenantAccessDeniedException e -> {
                log.warn("Tenant access denied: {}", e.getMessage());
                yield ResponseEntity.status(HttpStatus.FORBIDDEN)
                        .body(ErrorResponse.of(403, "Forbidden", e.getMessage(), path));
            }
            case PacsException e -> mapPacsException(e, path);
            case FileValidationException e -> {
                log.warn("File validation error: {}", e.getMessage());
                yield ResponseEntity.badRequest()
                        .body(ErrorResponse.of(400, "Bad Request", e.getMessage(), path));
            }
            case StorageCapacityExceededException e -> {
                log.warn("Storage capacity exceeded: {}", e.getMessage());
                yield ResponseEntity.status(HttpStatus.INSUFFICIENT_STORAGE)
                        .body(ErrorResponse.of(507, "Insufficient Storage", e.getMessage(), path));
            }
        };
    }

    private ResponseEntity<ErrorResponse> mapPacsException(PacsException e, String path) {
        return switch (e.getErrorType()) {
            case INVALID_STUDY_UID -> {
                log.warn("Invalid PACS request: {}", e.getMessage());
                yield ResponseEntity.badRequest()
                        .body(ErrorResponse.of(400, "Bad Request", e.getMessage(), path));
            }
            case STUDY_NOT_FOUND -> {
                log.warn("PACS study not found: {}", e.getMessage());
                yield ResponseEntity.status(HttpStatus.NOT_FOUND)
                        .body(ErrorResponse.of(404, "Not Found", e.getMessage(), path));
            }
            case STUDY_TOO_LARGE -> {
                log.warn("PACS study too large: {}", e.getMessage());
                yield ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE)
                        .body(ErrorResponse.of(413, "Payload Too Large", e.getMessage(), path));
            }
            case UNAVAILABLE, TIMEOUT -> {
                log.error("PACS connectivity issue: {}", e.getMessage(), e);
                yield ResponseEntity.status(HttpStatus.BAD_GATEWAY)
                        .body(ErrorResponse.of(502, "Bad Gateway", "PACS server is currently unavailable", path));
            }
            case PROTOCOL_ERROR -> {
                log.error("PACS protocol error: {}", e.getMessage(), e);
                yield ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                        .body(ErrorResponse.of(500, "Internal Server Error", "Error communicating with PACS", path));
            }
            case AUTHENTICATION_FAILED -> {
                log.warn("PACS authentication failed: {}", e.getMessage());
                yield ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                        .body(ErrorResponse.of(401, "Unauthorized", "PACS authentication failed", path));
            }
            case NOT_FOUND -> {
                log.warn("PACS resource not found: {}", e.getMessage());
                yield ResponseEntity.status(HttpStatus.NOT_FOUND)
                        .body(ErrorResponse.of(404, "Not Found", e.getMessage(), path));
            }
        };
    }

    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<ErrorResponse> handleResponseStatusException(ResponseStatusException ex,
                                                                      ServerWebExchange exchange) {
        String path = exchange.getRequest().getPath().value();
        HttpStatus status = HttpStatus.resolve(ex.getStatusCode().value());
        String message = ex.getReason() != null ? ex.getReason() : "Request rejected";
        String error = status != null ? status.name() : ex.getStatusCode().toString();
        log.warn("Request rejected: {}", message);
        return ResponseEntity.status(ex.getStatusCode())
                .body(ErrorResponse.of(ex.getStatusCode().value(), error, message, path));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ErrorResponse> handleGenericException(Exception ex, ServerWebExchange exchange) {
        String path = exchange.getRequest().getPath().value();
        log.error("Unhandled exception at {}: {}", path, ex.getMessage(), ex);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(ErrorResponse.of(500, "Internal Server Error", "An unexpected error occurred", path));
    }
}
