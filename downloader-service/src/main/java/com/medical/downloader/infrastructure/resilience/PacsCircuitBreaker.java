package com.medical.downloader.infrastructure.resilience;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.reactor.circuitbreaker.operator.CircuitBreakerOperator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.util.function.Function;

@Component
public class PacsCircuitBreaker {

    private static final Logger log = LoggerFactory.getLogger(PacsCircuitBreaker.class);
    
    private final boolean enabled;
    private final CircuitBreaker s3CircuitBreaker;
    private final CircuitBreaker dicomWebCircuitBreaker;

    public PacsCircuitBreaker(@Value("${pacs.circuit-breaker.enabled:false}") boolean enabled) {
        this.enabled = enabled;
        
        if (enabled) {
            // S3 Circuit Breaker - more aggressive due to critical path
            this.s3CircuitBreaker = CircuitBreaker.of("pacs-s3", CircuitBreakerConfig.custom()
                    .failureRateThreshold(50)
                    .waitDurationInOpenState(Duration.ofSeconds(30))
                    .slidingWindowSize(10)
                    .minimumNumberOfCalls(5)
                    .build());

            // DICOMweb Circuit Breaker - more lenient
            this.dicomWebCircuitBreaker = CircuitBreaker.of("pacs-dicomweb", CircuitBreakerConfig.custom()
                    .failureRateThreshold(60)
                    .waitDurationInOpenState(Duration.ofSeconds(60))
                    .slidingWindowSize(20)
                    .minimumNumberOfCalls(10)
                    .build());

            log.info("PACS Circuit Breakers ENABLED: S3={}, DICOMweb={}", 
                    s3CircuitBreaker.getState(), dicomWebCircuitBreaker.getState());
        } else {
            this.s3CircuitBreaker = null;
            this.dicomWebCircuitBreaker = null;
            log.info("PACS Circuit Breakers DISABLED");
        }
    }

    public <T> Function<Mono<T>, Mono<T>> applyS3CircuitBreaker() {
        if (!enabled) {
            return mono -> mono;
        }
        
        return mono -> mono
                .transformDeferred(CircuitBreakerOperator.of(s3CircuitBreaker))
                .doOnError(error -> log.warn("S3 PACS operation failed: {}", error.getMessage()))
                .onErrorResume(error -> {
                    if (s3CircuitBreaker.getState() == CircuitBreaker.State.OPEN) {
                        log.warn("S3 PACS circuit breaker is OPEN, falling back");
                    }
                    return Mono.error(error);
                });
    }

    public <T> Function<Flux<T>, Flux<T>> applyS3CircuitBreakerFlux() {
        if (!enabled) {
            return flux -> flux;
        }

        return flux -> flux
                .transformDeferred(CircuitBreakerOperator.of(s3CircuitBreaker))
                .doOnError(error -> log.warn("S3 PACS operation failed: {}", error.getMessage()))
                .onErrorResume(error -> {
                    if (s3CircuitBreaker.getState() == CircuitBreaker.State.OPEN) {
                        log.warn("S3 PACS circuit breaker is OPEN, falling back");
                    }
                    return Flux.error(error);
                });
    }

    public <T> Function<Flux<T>, Flux<T>> applyDicomWebCircuitBreaker() {
        if (!enabled) {
            return flux -> flux;
        }
        
        return flux -> flux
                .transformDeferred(CircuitBreakerOperator.of(dicomWebCircuitBreaker))
                .doOnError(error -> log.warn("DICOMweb PACS operation failed: {}", error.getMessage()))
                .onErrorResume(error -> {
                    if (dicomWebCircuitBreaker.getState() == CircuitBreaker.State.OPEN) {
                        log.warn("DICOMweb PACS circuit breaker is OPEN, falling back");
                    }
                    return Flux.error(error);
                });
    }

    public <T> Function<Mono<T>, Mono<T>> applyDicomWebCircuitBreakerMono() {
        if (!enabled) {
            return mono -> mono;
        }

        return mono -> mono
                .transformDeferred(CircuitBreakerOperator.of(dicomWebCircuitBreaker))
                .doOnError(error -> log.warn("DICOMweb PACS operation failed: {}", error.getMessage()))
                .onErrorResume(error -> {
                    if (dicomWebCircuitBreaker.getState() == CircuitBreaker.State.OPEN) {
                        log.warn("DICOMweb PACS circuit breaker is OPEN, falling back");
                    }
                    return Mono.error(error);
                });
    }

    public boolean isEnabled() {
        return enabled;
    }

    public CircuitBreaker.State getS3CircuitBreakerState() {
        return enabled ? s3CircuitBreaker.getState() : CircuitBreaker.State.CLOSED;
    }

    public CircuitBreaker.State getDicomWebCircuitBreakerState() {
        return enabled ? dicomWebCircuitBreaker.getState() : CircuitBreaker.State.CLOSED;
    }
}
