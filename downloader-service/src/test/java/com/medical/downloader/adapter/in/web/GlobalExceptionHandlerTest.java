package com.medical.downloader.adapter.in.web;

import com.medical.downloader.adapter.in.web.dto.ErrorResponse;
import com.medical.common.domain.exception.FileNotFoundException;
import com.medical.common.domain.exception.PacsException;
import com.medical.common.domain.exception.PacsException.ErrorType;
import com.medical.common.domain.exception.TenantAccessDeniedException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.server.ServerWebExchange;

import static org.assertj.core.api.Assertions.assertThat;

class GlobalExceptionHandlerTest {

    private GlobalExceptionHandler handler;

    @BeforeEach
    void setUp() {
        handler = new GlobalExceptionHandler();
    }

    private ServerWebExchange mockExchange(String path) {
        return MockServerWebExchange.from(MockServerHttpRequest.get(path).build());
    }

    @Test
    @DisplayName("should map FileNotFoundException to 404")
    void shouldMapFileNotFoundTo404() {
        var ex = new FileNotFoundException("abc-123");
        ResponseEntity<ErrorResponse> response = handler.handleDomainException(ex, mockExchange("/api/v1/files/download/abc-123"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().status()).isEqualTo(404);
    }

    @Test
    @DisplayName("should map TenantAccessDeniedException to 403")
    void shouldMapTenantAccessDeniedTo403() {
        var ex = new TenantAccessDeniedException("tenant-1", "file-123");
        ResponseEntity<ErrorResponse> response = handler.handleDomainException(ex, mockExchange("/api/v1/files/status/123"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().status()).isEqualTo(403);
    }

    @Test
    @DisplayName("should map PacsException INVALID_STUDY_UID to 400")
    void shouldMapInvalidStudyUidTo400() {
        var ex = new PacsException(ErrorType.INVALID_STUDY_UID, "Bad UID");
        ResponseEntity<ErrorResponse> response = handler.handleDomainException(ex, mockExchange("/api/v1/pacs/studies/bad/download"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(response.getBody().status()).isEqualTo(400);
    }

    @Test
    @DisplayName("should map PacsException STUDY_NOT_FOUND to 404")
    void shouldMapStudyNotFoundTo404() {
        var ex = new PacsException(ErrorType.STUDY_NOT_FOUND, "Study not found");
        ResponseEntity<ErrorResponse> response = handler.handleDomainException(ex, mockExchange("/api/v1/pacs/studies/1.2.3/download"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(response.getBody().status()).isEqualTo(404);
    }

    @Test
    @DisplayName("should map PacsException STUDY_TOO_LARGE to 413")
    void shouldMapStudyTooLargeTo413() {
        var ex = new PacsException(ErrorType.STUDY_TOO_LARGE, "Too many instances");
        ResponseEntity<ErrorResponse> response = handler.handleDomainException(ex, mockExchange("/api/v1/pacs/studies/1.2.3/download"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.PAYLOAD_TOO_LARGE);
        assertThat(response.getBody().status()).isEqualTo(413);
    }

    @Test
    @DisplayName("should map PacsException UNAVAILABLE to 502")
    void shouldMapUnavailableTo502() {
        var ex = new PacsException(ErrorType.UNAVAILABLE, "PACS unreachable");
        ResponseEntity<ErrorResponse> response = handler.handleDomainException(ex, mockExchange("/api/v1/pacs/studies/1.2.3/download"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_GATEWAY);
        assertThat(response.getBody().status()).isEqualTo(502);
    }

    @Test
    @DisplayName("should map PacsException TIMEOUT to 502")
    void shouldMapTimeoutTo502() {
        var ex = new PacsException(ErrorType.TIMEOUT, "PACS timeout");
        ResponseEntity<ErrorResponse> response = handler.handleDomainException(ex, mockExchange("/api/v1/pacs/studies/1.2.3/download"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_GATEWAY);
        assertThat(response.getBody().status()).isEqualTo(502);
    }

    @Test
    @DisplayName("should map PacsException PROTOCOL_ERROR to 500")
    void shouldMapProtocolErrorTo500() {
        var ex = new PacsException(ErrorType.PROTOCOL_ERROR, "Parsing failed");
        ResponseEntity<ErrorResponse> response = handler.handleDomainException(ex, mockExchange("/api/v1/pacs/studies/1.2.3/download"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
        assertThat(response.getBody().status()).isEqualTo(500);
    }

    @Test
    @DisplayName("should map generic exception to 500")
    void shouldMapGenericExceptionTo500() {
        var ex = new RuntimeException("Something unexpected");
        ResponseEntity<ErrorResponse> response = handler.handleGenericException(ex, mockExchange("/api/v1/files"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().message()).isEqualTo("An unexpected error occurred");
    }

    @Test
    @DisplayName("should include path in error response")
    void shouldIncludePathInErrorResponse() {
        var ex = new FileNotFoundException("xyz");
        String path = "/api/v1/files/download/xyz";
        ResponseEntity<ErrorResponse> response = handler.handleDomainException(ex, mockExchange(path));

        assertThat(response.getBody().path()).isEqualTo(path);
    }

    @Test
    @DisplayName("should include timestamp in error response")
    void shouldIncludeTimestampInErrorResponse() {
        var ex = new FileNotFoundException("xyz");
        ResponseEntity<ErrorResponse> response = handler.handleDomainException(ex, mockExchange("/test"));

        assertThat(response.getBody().timestamp()).isNotNull();
    }
}
