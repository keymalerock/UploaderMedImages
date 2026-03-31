package com.medical.uploader.application.usecase;

import com.medical.common.domain.model.FileMetadata;
import com.medical.common.domain.model.ProcessingStatus;
import com.medical.uploader.application.pipeline.ScanPipeline;
import com.medical.uploader.application.pipeline.TransferPipeline;
import com.medical.uploader.domain.port.FileMetadataRepository;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;
import reactor.core.Disposable;

import java.nio.file.Path;
import java.time.Duration;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

@Service
public class FileProcessingUseCase {

    private static final Logger log = LoggerFactory.getLogger(FileProcessingUseCase.class);

    private final ScanPipeline scanPipeline;
    private final TransferPipeline transferPipeline;
    private final FileMetadataRepository metadataRepository;
    private final AuditUseCase auditUseCase;
    private final int maxConcurrency;

    private static final int PROCESSING_QUEUE_CAPACITY = 1024;
    private final Set<UUID> queuedFiles = ConcurrentHashMap.newKeySet();
    private final AtomicReference<Sinks.Many<FileMetadata>> processingQueueRef = new AtomicReference<>();
    private volatile Disposable processingSubscription;
    private final AtomicBoolean recoveryInProgress = new AtomicBoolean(false);
    private final AtomicBoolean workerRestartInProgress = new AtomicBoolean(false);
    private final AtomicInteger consecutiveFailures = new AtomicInteger(0);

    public FileProcessingUseCase(ScanPipeline scanPipeline,
                                  TransferPipeline transferPipeline,
                                  FileMetadataRepository metadataRepository,
                                  AuditUseCase auditUseCase,
                                  @Value("${upload.processing.max-concurrency:2}") int maxConcurrency) {
        this.scanPipeline = scanPipeline;
        this.transferPipeline = transferPipeline;
        this.metadataRepository = metadataRepository;
        this.auditUseCase = auditUseCase;
        this.maxConcurrency = Math.max(1, maxConcurrency);
    }

    @PostConstruct
    synchronized void startProcessingWorker() {
        if (processingSubscription != null && !processingSubscription.isDisposed()) {
            return;
        }

        Sinks.Many<FileMetadata> newSink = Sinks.many().multicast().onBackpressureBuffer(PROCESSING_QUEUE_CAPACITY);
        processingQueueRef.set(newSink);

        processingSubscription = newSink.asFlux()
                .flatMap(this::processQueuedFile, maxConcurrency)
                .subscribe(
                        ignored -> consecutiveFailures.set(0),
                        error -> {
                            log.error("File processing worker terminated unexpectedly (failure #{}): {}", 
                                    consecutiveFailures.get() + 1, error.getMessage(), error);
                            scheduleWorkerRestart();
                        }
                );
    }

    private void scheduleWorkerRestart() {
        if (!workerRestartInProgress.compareAndSet(false, true)) {
            log.warn("Worker restart already in progress, skipping duplicate restart");
            return;
        }

        int failures = consecutiveFailures.incrementAndGet();
        
        long delayMs = Math.min(1000L * (1L << Math.min(failures - 1, 4)), 30000L);  // exponential backoff, max 30s
        
        log.info("Scheduling worker restart in {} ms (consecutive failures: {})", delayMs, failures);
        
        Mono.delay(Duration.ofMillis(delayMs))
                .then(Mono.fromRunnable(() -> {
                    workerRestartInProgress.set(false);
                    if (processingSubscription == null || processingSubscription.isDisposed()) {
                        log.info("Restarting file processing worker");
                        startProcessingWorker();
                    } else {
                        log.info("Worker already active, canceling restart");
                    }
                }))
                .subscribe();
    }

    @PreDestroy
    void stopProcessingWorker() {
        if (processingSubscription != null && !processingSubscription.isDisposed()) {
            processingSubscription.dispose();
        }
    }

    @EventListener(ApplicationReadyEvent.class)
    void recoverPendingFilesOnStartup() {
        recoverPendingFiles("startup");
    }

    @Scheduled(fixedDelayString = "${upload.processing.recovery-interval-ms:15000}")
    void recoverPendingFilesPeriodically() {
        recoverPendingFiles("scheduled");
    }

    private void recoverPendingFiles(String source) {
        if (!recoveryInProgress.compareAndSet(false, true)) {
            log.debug("Skipping overlapping recovery run ({})", source);
            return;
        }

        metadataRepository.findRecoverableProcessingCandidates()
                .take(200)
                .doOnNext(this::submit)
                .doOnError(error -> log.error("Failed to recover pending upload processing jobs: {}",
                        error.getMessage(), error))
                .doFinally(signal -> recoveryInProgress.set(false))
                .subscribe(
                        ignored -> { },
                        error -> log.error("Pending upload recovery flow terminated unexpectedly ({}): {}",
                                source, error.getMessage(), error)
                );
    }

    public void submit(FileMetadata metadata) {
        UUID fileId = metadata.getId();
        if (fileId == null) {
            log.warn("Skipping background processing submission because file metadata has no id");
            return;
        }

        if (!queuedFiles.add(fileId)) {
            log.debug("File {} is already queued or being processed", fileId);
            return;
        }

        if (processingSubscription == null || processingSubscription.isDisposed()) {
            startProcessingWorker();
        }

        Sinks.Many<FileMetadata> sink = processingQueueRef.get();
        if (sink == null) {
            startProcessingWorker();
            sink = processingQueueRef.get();
        }

        Sinks.EmitResult emitResult = sink.tryEmitNext(metadata);
        if (emitResult.isFailure()) {
            startProcessingWorker();
            sink = processingQueueRef.get();
            if (sink != null) {
                emitResult = sink.tryEmitNext(metadata);
            }
        }

        if (emitResult.isFailure()) {
            queuedFiles.remove(fileId);
            log.error("Failed to queue file {} for background processing: {}", fileId, emitResult);
        }
    }

    public Mono<Void> processFileAsync(FileMetadata metadata) {
        UUID fileId = metadata.getId();

        return metadataRepository.claimForProcessing(fileId, ProcessingStatus.UPLOADED, ProcessingStatus.SCANNING)
                .flatMap(claimed -> {
                    if (!claimed) {
                        log.debug("File {} already claimed by another processor, skipping", fileId);
                        return Mono.empty();
                    }
                    return metadataRepository.findById(fileId)
                            .flatMap(this::processClaimedFile);
                });
    }

    private Mono<Void> processClaimedFile(FileMetadata metadata) {
        UUID fileId = metadata.getId();
        String tenantId = metadata.getTenantId();
        Path filePath = Path.of(metadata.getLocalPath());
        String objectKey = tenantId + "/" + metadata.getStoredFilename();

        log.info("Processing claimed file {} (tenant: {}, status: {})", fileId, tenantId, metadata.getProcessingStatus());

        return scanPipeline.execute(fileId, tenantId, filePath)
                .flatMap(scanOutcome -> {
                    if (scanOutcome.shouldAbortTransfer()) {
                        log.warn("File {} cannot be transferred after scan status {}. Aborting PACS transfer.",
                                fileId, scanOutcome.status());
                        return safeAudit(
                                auditUseCase.logAction(fileId, tenantId, "PROCESSING_ABORTED",
                                        "Scan blocked PACS transfer with status " + scanOutcome.status()
                                                + ": " + scanOutcome.message(),
                                        "SYSTEM").then(),
                                "abort-processing audit for file " + fileId
                        );
                    }

                    return transferPipeline.execute(metadata, filePath, objectKey);
                })
                .onErrorResume(error -> handleUnexpectedProcessingError(fileId, tenantId, error));
    }

    private Mono<Void> processQueuedFile(FileMetadata metadata) {
        UUID fileId = metadata.getId();
        ProcessingStatus currentStatus = metadata.getProcessingStatus();

        return attemptClaim(fileId, currentStatus)
                .flatMap(claimed -> {
                    if (!claimed) {
                        log.debug("File {} already claimed by another instance, skipping", fileId);
                        return Mono.<Void>empty();
                    }
                    return metadataRepository.findById(fileId)
                            .flatMap(fresh -> resumeProcessing(fresh, currentStatus));
                })
                .onErrorResume(error -> {
                    log.error("Unhandled background processing error for file {}: {}",
                            fileId, error.getMessage(), error);
                    return Mono.empty();
                })
                .doFinally(signalType -> queuedFiles.remove(fileId));
    }

    private Mono<Boolean> attemptClaim(UUID fileId, ProcessingStatus currentStatus) {
        return switch (currentStatus) {
            case UPLOADED -> metadataRepository.claimForProcessing(
                    fileId, ProcessingStatus.UPLOADED, ProcessingStatus.SCANNING);
            case SCANNING -> metadataRepository.claimForProcessing(
                    fileId, ProcessingStatus.SCANNING, ProcessingStatus.SCANNING);
            case SCAN_PASSED -> metadataRepository.claimForProcessing(
                    fileId, ProcessingStatus.SCAN_PASSED, ProcessingStatus.TRANSFERRING);
            case TRANSFERRING -> metadataRepository.claimForProcessing(
                    fileId, ProcessingStatus.TRANSFERRING, ProcessingStatus.TRANSFERRING);
            default -> Mono.just(false);
        };
    }

    private Mono<Void> resumeProcessing(FileMetadata fresh, ProcessingStatus claimedFromStatus) {
        UUID fileId = fresh.getId();
        String tenantId = fresh.getTenantId();
        Path filePath = Path.of(fresh.getLocalPath());
        String objectKey = tenantId + "/" + fresh.getStoredFilename();

        return switch (claimedFromStatus) {
            case UPLOADED, SCANNING -> processClaimedFile(fresh);
            case SCAN_PASSED, TRANSFERRING -> {
                log.info("Resuming PACS transfer for file {} (recovered from {})", fileId, claimedFromStatus);
                yield transferPipeline.execute(fresh, filePath, objectKey);
            }
            default -> {
                log.debug("File {} in non-recoverable status {}, skipping", fileId, claimedFromStatus);
                yield Mono.empty();
            }
        };
    }

    private Mono<Void> handleUnexpectedProcessingError(UUID fileId, String tenantId, Throwable error) {
        log.error("Unexpected error processing file {}: {}", fileId, error.getMessage(), error);
        String errorMessage = buildErrorMessage(error);

        return metadataRepository.updateProcessingStatus(fileId, ProcessingStatus.TRANSFER_FAILED)
                .onErrorResume(updateError -> {
                    log.error("Failed to persist fallback processing status for file {}: {}",
                            fileId, updateError.getMessage(), updateError);
                    return Mono.empty();
                })
                .then(safeAudit(
                        auditUseCase.logAction(fileId, tenantId, "PROCESSING_ERROR",
                                "Unexpected error: " + errorMessage, "SYSTEM").then(),
                        "processing-error audit for file " + fileId
                ));
    }

    private Mono<Void> safeAudit(Mono<Void> auditOperation, String description) {
        return auditOperation.onErrorResume(error -> {
            log.warn("Ignoring audit failure during {}: {}", description, error.getMessage(), error);
            return Mono.empty();
        });
    }

    private String buildErrorMessage(Throwable error) {
        if (error == null) {
            return "Unknown error";
        }

        String message = error.getMessage();
        if (message == null || message.isBlank()) {
            return error.getClass().getSimpleName();
        }

        return message;
    }

}
