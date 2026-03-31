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
import org.springframework.beans.factory.annotation.Value;
import reactor.core.publisher.Mono;
import software.amazon.awssdk.core.async.AsyncRequestBody;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.services.s3.S3AsyncClient;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;

import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.CompletionException;

public class S3PacsTransferAdapter implements PacsTransferPort {

    private static final Logger log = LoggerFactory.getLogger(S3PacsTransferAdapter.class);

    private final S3AsyncClient s3Client;
    private final CircuitBreaker circuitBreaker;

    @Value("${pacs.s3.bucket}")
    private String bucket;

    @Value("${pacs.transfer.max-retries:2}")
    private int maxRetries;

    public S3PacsTransferAdapter(S3AsyncClient s3Client) {
        this.s3Client = s3Client;
        this.circuitBreaker = CircuitBreaker.of("pacs-s3-transfer",
                CircuitBreakerConfig.custom()
                        .slidingWindowType(CircuitBreakerConfig.SlidingWindowType.COUNT_BASED)
                        .slidingWindowSize(10)
                        .failureRateThreshold(50)
                        .waitDurationInOpenState(Duration.ofSeconds(30))
                        .permittedNumberOfCallsInHalfOpenState(3)
                        .recordExceptions(PacsException.class, SdkClientException.class,
                                S3Exception.class, CompletionException.class)
                        .build());
    }

    @PostConstruct
    void logCircuitBreakerConfig() {
        log.info("PACS S3 circuit breaker initialized: slidingWindow=10, failureThreshold=50%, waitDuration=30s");
        circuitBreaker.getEventPublisher()
                .onStateTransition(event -> log.warn("PACS S3 circuit breaker state: {}", event.getStateTransition()));
    }

    @Override
    public Mono<TransferResult> transferWithRetry(Path filePath, String objectKey, String contentType) {
        return Mono.defer(() -> attemptTransfer(filePath, objectKey, contentType, 1))
                .transformDeferred(CircuitBreakerOperator.of(circuitBreaker))
                .onErrorResume(CallNotPermittedException.class, e -> {
                    log.warn("PACS S3 circuit breaker is OPEN — fast-failing transfer for {}", objectKey);
                    return Mono.just(new TransferResult(false, null, 0,
                            "PACS storage circuit breaker open — service temporarily unavailable"));
                });
    }

    private Mono<TransferResult> attemptTransfer(Path filePath, String objectKey, String contentType, int attempt) {
        return transfer(filePath, objectKey, contentType)
                .map(key -> new TransferResult(true, key, attempt, null))
                .onErrorResume(e -> {
                    log.warn("PACS transfer attempt {} failed for {}: {}", attempt, objectKey, e.getMessage());

                    if (attempt <= maxRetries) {
                        Duration backoff = Duration.ofSeconds((long) Math.pow(2, attempt));
                        log.info("Retrying PACS transfer for {} (attempt {}) after {}s backoff",
                                objectKey, attempt + 1, backoff.toSeconds());
                        return Mono.delay(backoff)
                                .then(attemptTransfer(filePath, objectKey, contentType, attempt + 1));
                    }

                    log.error("PACS transfer exhausted all retries for {}", objectKey);
                    return Mono.just(new TransferResult(false, null, attempt, e.getMessage()));
                });
    }

    private Mono<String> transfer(Path filePath, String objectKey, String contentType) {
        return Mono.fromFuture(() -> {
            PutObjectRequest request = PutObjectRequest.builder()
                    .bucket(bucket)
                    .key(objectKey)
                    .contentType(contentType)
                    .build();

            log.info("Uploading to PACS S3: bucket={}, key={}", bucket, objectKey);
            return s3Client.putObject(request, AsyncRequestBody.fromFile(filePath));
        })
        .map(response -> {
            if (response.sdkHttpResponse().isSuccessful()) {
                log.info("Successfully transferred to PACS: {}", objectKey);
                return objectKey;
            }
            int statusCode = response.sdkHttpResponse().statusCode();
            throw new PacsException(
                    statusCode >= 500 ? PacsException.ErrorType.UNAVAILABLE : PacsException.ErrorType.PROTOCOL_ERROR,
                    "S3 upload failed with status " + statusCode + " for key: " + objectKey);
        })
        .onErrorMap(e -> !(e instanceof PacsException), e -> mapS3Exception(e, objectKey));
    }

    private PacsException mapS3Exception(Throwable ex, String objectKey) {
        Throwable cause = ex instanceof CompletionException ? ex.getCause() : ex;

        if (cause instanceof S3Exception s3e) {
            int status = s3e.statusCode();
            if (status == 503 || status == 500) {
                return new PacsException(PacsException.ErrorType.UNAVAILABLE,
                        "PACS storage unavailable (S3 " + status + "): " + objectKey, s3e);
            }
            return new PacsException(PacsException.ErrorType.PROTOCOL_ERROR,
                    "S3 error (" + status + ") for key " + objectKey + ": " + s3e.getMessage(), s3e);
        }

        if (cause instanceof SdkClientException) {
            String msg = cause.getMessage() != null ? cause.getMessage().toLowerCase() : "";
            if (msg.contains("timeout") || msg.contains("timed out")) {
                return new PacsException(PacsException.ErrorType.TIMEOUT,
                        "PACS storage timeout for key: " + objectKey, cause);
            }
            return new PacsException(PacsException.ErrorType.UNAVAILABLE,
                    "PACS storage connection error for key: " + objectKey, cause);
        }

        return new PacsException(PacsException.ErrorType.PROTOCOL_ERROR,
                "Unexpected error during PACS transfer for key: " + objectKey, cause);
    }
}
