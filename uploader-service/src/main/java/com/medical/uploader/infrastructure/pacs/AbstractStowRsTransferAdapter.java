package com.medical.uploader.infrastructure.pacs;

import com.medical.common.domain.exception.PacsException;
import com.medical.uploader.domain.port.PacsTransferPort;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.reactor.circuitbreaker.operator.CircuitBreakerOperator;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.core.io.buffer.DefaultDataBufferFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.CompletionException;

public abstract class AbstractStowRsTransferAdapter implements PacsTransferPort {

    protected final Logger log = LoggerFactory.getLogger(getClass());

    private final WebClient webClient;
    private final CircuitBreaker circuitBreaker;
    private final String protocolLabel;

    protected AbstractStowRsTransferAdapter(WebClient.Builder webClientBuilder, String protocolLabel) {
        this.protocolLabel = protocolLabel;
        this.webClient = webClientBuilder
                .codecs(configurer -> configurer.defaultCodecs().maxInMemorySize(10 * 1024 * 1024)) // 10MB
                .build();

        this.circuitBreaker = CircuitBreaker.of("pacs-" + protocolLabel.toLowerCase() + "-transfer",
                CircuitBreakerConfig.custom()
                        .slidingWindowType(CircuitBreakerConfig.SlidingWindowType.COUNT_BASED)
                        .slidingWindowSize(10)
                        .failureRateThreshold(50)
                        .waitDurationInOpenState(Duration.ofSeconds(30))
                        .permittedNumberOfCallsInHalfOpenState(3)
                        .recordExceptions(PacsException.class, CompletionException.class)
                        .build());
    }

    protected abstract String getBaseUrl();
    protected abstract String getAuthToken();
    protected abstract int getTimeoutMs();
    protected abstract int getMaxRetries();

    @PostConstruct
    void logCircuitBreakerConfig() {
        log.info("PACS {} circuit breaker initialized: slidingWindow=10, failureThreshold=50%, waitDuration=30s",
                protocolLabel);
        circuitBreaker.getEventPublisher()
                .onStateTransition(event -> log.warn("PACS {} circuit breaker state: {}",
                        protocolLabel, event.getStateTransition()));
    }

    @Override
    public Mono<TransferResult> transferWithRetry(Path filePath, String objectKey, String contentType) {
        return Mono.defer(() -> attemptTransfer(filePath, objectKey, contentType, 1))
                .transformDeferred(CircuitBreakerOperator.of(circuitBreaker))
                .onErrorResume(CallNotPermittedException.class, e -> {
                    log.warn("PACS {} circuit breaker is OPEN — fast-failing transfer for {}", protocolLabel, objectKey);
                    return Mono.just(new TransferResult(false, null, 0,
                            "PACS " + protocolLabel + " circuit breaker open — service temporarily unavailable"));
                });
    }

    private Mono<TransferResult> attemptTransfer(Path filePath, String objectKey, String contentType, int attempt) {
        return transfer(filePath, objectKey, contentType)
                .map(key -> new TransferResult(true, key, attempt, null))
                .onErrorResume(e -> {
                    log.warn("PACS {} transfer attempt {} failed for {}: {}", protocolLabel, attempt, objectKey, e.getMessage());

                    if (attempt <= getMaxRetries()) {
                        Duration backoff = Duration.ofSeconds((long) Math.pow(2, attempt));
                        log.info("Retrying PACS {} transfer for {} (attempt {}) after {}s backoff",
                                protocolLabel, objectKey, attempt + 1, backoff.toSeconds());
                        return Mono.delay(backoff)
                                .then(attemptTransfer(filePath, objectKey, contentType, attempt + 1));
                    }

                    log.error("PACS {} transfer exhausted all retries for {}", protocolLabel, objectKey);
                    return Mono.just(new TransferResult(false, null, attempt, e.getMessage()));
                });
    }

    private Mono<String> transfer(Path filePath, String objectKey, String contentType) {
        String baseUrl = getBaseUrl();
        String stowUrl = baseUrl.endsWith("/") ? baseUrl + "studies" : baseUrl + "/studies";

        log.info("STOW-RS upload to PACS ({}): url={}, objectKey={}, file={}", protocolLabel, stowUrl, objectKey, filePath.getFileName());

        FileSystemResource fileResource = new FileSystemResource(filePath);
        if (!fileResource.exists()) {
            return Mono.error(new PacsException(PacsException.ErrorType.PROTOCOL_ERROR,
                    "File not found for STOW-RS upload: " + filePath));
        }

        String boundary = "STOW_BOUNDARY";
        MediaType multipartRelated = MediaType.parseMediaType(
                "multipart/related; type=\"application/dicom\"; boundary=" + boundary);

        byte[] boundaryBytes = ("--" + boundary + "\r\n" +
                "Content-Type: application/dicom\r\n\r\n").getBytes(StandardCharsets.UTF_8);
        byte[] endBoundaryBytes = ("\r\n--" + boundary + "--").getBytes(StandardCharsets.UTF_8);

        Flux<DataBuffer> requestBody = Flux.concat(
                Mono.just(DefaultDataBufferFactory.sharedInstance.wrap(boundaryBytes)),
                DataBufferUtils.read(fileResource, DefaultDataBufferFactory.sharedInstance, 8192),
                Mono.just(DefaultDataBufferFactory.sharedInstance.wrap(endBoundaryBytes))
        );

        WebClient.RequestHeadersSpec<?> request = webClient.post()
                .uri(stowUrl)
                .contentType(multipartRelated)
                .header(HttpHeaders.ACCEPT, "application/dicom+json")
                .body(requestBody, DataBuffer.class);

        String authToken = getAuthToken();
        if (authToken != null && !authToken.trim().isEmpty()) {
            request = request.header(HttpHeaders.AUTHORIZATION, "Bearer " + authToken);
        }

        return request.retrieve()
                .onStatus(HttpStatusCode::is4xxClientError, response ->
                        response.bodyToMono(String.class)
                                .defaultIfEmpty("No details")
                                .flatMap(body -> Mono.error(new PacsException(
                                        PacsException.ErrorType.PROTOCOL_ERROR,
                                        "STOW-RS rejected (HTTP " + response.statusCode().value() + "): " + body))))
                .onStatus(HttpStatusCode::is5xxServerError, response ->
                        response.bodyToMono(String.class)
                                .defaultIfEmpty("No details")
                                .flatMap(body -> Mono.error(new PacsException(
                                        PacsException.ErrorType.UNAVAILABLE,
                                        "PACS server error (HTTP " + response.statusCode().value() + "): " + body))))
                .bodyToMono(String.class)
                .timeout(Duration.ofMillis(getTimeoutMs()))
                .map(response -> {
                    log.info("STOW-RS upload successful for {}: response={}", objectKey,
                            response != null && response.length() > 200 ? response.substring(0, 200) + "..." : response);
                    return objectKey;
                })
                .onErrorMap(e -> !(e instanceof PacsException), e -> mapException(e, objectKey));
    }

    private PacsException mapException(Throwable ex, String objectKey) {
        String message = ex.getMessage() != null ? ex.getMessage().toLowerCase() : "";

        if (message.contains("timeout") || message.contains("timed out")) {
            return new PacsException(PacsException.ErrorType.TIMEOUT,
                    "PACS " + protocolLabel + " timeout for key: " + objectKey, ex);
        }

        if (message.contains("connection") || message.contains("network") ||
            message.contains("unreachable") || message.contains("refused")) {
            return new PacsException(PacsException.ErrorType.UNAVAILABLE,
                    "PACS " + protocolLabel + " connection error for key: " + objectKey, ex);
        }

        if (message.contains("401") || message.contains("403") || message.contains("unauthorized")) {
            return new PacsException(PacsException.ErrorType.AUTHENTICATION_FAILED,
                    "PACS " + protocolLabel + " authentication failed for key: " + objectKey, ex);
        }

        if (message.contains("404") || message.contains("not found")) {
            return new PacsException(PacsException.ErrorType.NOT_FOUND,
                    "PACS " + protocolLabel + " endpoint not found for key: " + objectKey, ex);
        }

        if (message.contains("400") || message.contains("bad request")) {
            return new PacsException(PacsException.ErrorType.PROTOCOL_ERROR,
                    "PACS " + protocolLabel + " protocol error for key: " + objectKey, ex);
        }

        if (message.contains("500") || message.contains("502") || message.contains("503") || message.contains("504")) {
            return new PacsException(PacsException.ErrorType.UNAVAILABLE,
                    "PACS " + protocolLabel + " server error for key: " + objectKey, ex);
        }

        return new PacsException(PacsException.ErrorType.PROTOCOL_ERROR,
                "Unexpected error during PACS " + protocolLabel + " transfer for key: " + objectKey, ex);
    }
}
