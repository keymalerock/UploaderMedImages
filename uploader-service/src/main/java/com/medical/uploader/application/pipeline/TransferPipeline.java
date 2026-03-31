package com.medical.uploader.application.pipeline;

import com.medical.common.domain.model.FileMetadata;
import com.medical.common.domain.model.ProcessingStatus;
import com.medical.common.domain.model.TransferStatus;
import com.medical.uploader.application.usecase.AuditUseCase;
import com.medical.uploader.domain.port.FileMetadataRepository;
import com.medical.uploader.domain.port.FileStoragePort;
import com.medical.uploader.domain.port.PacsTransferPort;
import com.medical.uploader.infrastructure.metrics.UploadMetrics;
import com.medical.uploader.application.service.ZipService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Component
public class TransferPipeline {

    private static final Logger log = LoggerFactory.getLogger(TransferPipeline.class);

    private final PacsTransferPort pacsTransferPort;
    private final FileMetadataRepository metadataRepository;
    private final AuditUseCase auditUseCase;
    private final FileStoragePort storagePort;
    private final boolean deleteLocalAfterTransfer;
    private final UploadMetrics uploadMetrics;
    private final ZipService zipService;
    private final String storageType;
    private final int zipTransferConcurrency;

    public TransferPipeline(PacsTransferPort pacsTransferPort,
                            FileMetadataRepository metadataRepository,
                            AuditUseCase auditUseCase,
                            FileStoragePort storagePort,
                            @Value("${upload.processing.delete-local-after-transfer:true}") boolean deleteLocalAfterTransfer,
                            UploadMetrics uploadMetrics,
                            ZipService zipService,
                            @Value("${pacs.storage-type:s3}") String storageType,
                            @Value("${upload.zip-transfer-concurrency:8}") int zipTransferConcurrency) {
        this.pacsTransferPort = pacsTransferPort;
        this.metadataRepository = metadataRepository;
        this.auditUseCase = auditUseCase;
        this.storagePort = storagePort;
        this.deleteLocalAfterTransfer = deleteLocalAfterTransfer;
        this.uploadMetrics = uploadMetrics;
        this.zipService = zipService;
        this.storageType = storageType;
        this.zipTransferConcurrency = zipTransferConcurrency;
    }

    public Mono<Void> execute(FileMetadata metadata, Path filePath, String objectKey) {
        UUID fileId = metadata.getId();
        String tenantId = metadata.getTenantId();
        Instant transferStart = Instant.now();

        return markTransferInProgress(fileId)
                .then(performTransfer(metadata, filePath, objectKey))
                .flatMap(transferResult -> {
                    if (transferResult.success()) {
                        uploadMetrics.recordTransferSuccess(Duration.between(transferStart, Instant.now()));
                        log.info("PACS transfer successful for file {} after {} attempt(s)",
                                fileId, transferResult.attempts());
                        return metadataRepository.updateTransferSuccess(
                                        fileId,
                                        TransferStatus.COMPLETED,
                                        ProcessingStatus.TRANSFERRED,
                                        transferResult.objectKey())
                                .then(safeAudit(
                                        auditUseCase.logTransferSuccess(fileId, tenantId, transferResult.objectKey()),
                                        "transfer-success audit for file " + fileId
                                ))
                                .then(cleanupTransferredFile(fileId, filePath));
                    }

                    uploadMetrics.recordTransferFailure();
                    log.error("PACS transfer failed for file {} after {} attempt(s): {}",
                            fileId, transferResult.attempts(), transferResult.errorMessage());
                    return persistTransferFailure(fileId, tenantId, transferResult.errorMessage(), transferResult.attempts());
                })
                .onErrorResume(error -> {
                    uploadMetrics.recordTransferFailure();
                    return persistTransferFailure(fileId, tenantId, buildErrorMessage(error), 1);
                });
    }

    private Mono<PacsTransferPort.TransferResult> performTransfer(FileMetadata metadata, Path filePath, String objectKey) {
        boolean isZip = "application/zip".equalsIgnoreCase(metadata.getContentType()) ||
                        (metadata.getOriginalFilename() != null && metadata.getOriginalFilename().toLowerCase().endsWith(".zip"));
        boolean needsDecomposition = !"s3".equalsIgnoreCase(storageType);

        if (isZip && needsDecomposition) {
            log.info("Decomposing ZIP file for direct PACS transfer: {}", metadata.getOriginalFilename());
            return processZipForPacs(metadata, filePath, objectKey);
        }

        return pacsTransferPort.transferWithRetry(filePath, objectKey, metadata.getContentType());
    }

    private Mono<PacsTransferPort.TransferResult> processZipForPacs(FileMetadata metadata, Path filePath, String objectKey) {
        return Mono.defer(() -> {
            try {
                Path tempDir = Files.createTempDirectory("uploader-unzip-" + metadata.getId());
                return Mono.fromCallable(() -> zipService.unzip(filePath, tempDir))
                        .flatMap(files -> {
                            if (files.isEmpty()) {
                                return Mono.just(new PacsTransferPort.TransferResult(false, null, 1, "Empty ZIP file"));
                            }
                            return Flux.fromIterable(files)
                                    .flatMap(file -> {
                                        String contentType = file.getFileName().toString().toLowerCase().endsWith(".pdf") ?
                                                "application/pdf" : "application/dicom";
                                        return pacsTransferPort.transferWithRetry(file, objectKey + "/" + file.getFileName(), contentType);
                                    }, zipTransferConcurrency) // Configurable concurrency for ZIP file transfers
                                    .collectList()
                                    .map(results -> {
                                        long successful = results.stream().filter(PacsTransferPort.TransferResult::success).count();
                                        if (successful == results.size()) {
                                            return new PacsTransferPort.TransferResult(true, objectKey, 1, null);
                                        } else {
                                            String error = results.stream()
                                                    .filter(r -> !r.success())
                                                    .map(PacsTransferPort.TransferResult::errorMessage)
                                                    .findFirst()
                                                    .orElse("Partial ZIP transfer failure");
                                            return new PacsTransferPort.TransferResult(false, null, 1,
                                                    "ZIP transfer failed (" + successful + "/" + results.size() + "): " + error);
                                        }
                                    });
                        })
                        .doFinally(signal -> cleanupTempDir(tempDir));
            } catch (IOException e) {
                return Mono.just(new PacsTransferPort.TransferResult(false, null, 1, "ZIP extraction failed: " + e.getMessage()));
            }
        });
    }

    private void cleanupTempDir(Path tempDir) {
        try {
            if (Files.exists(tempDir)) {
                Files.walk(tempDir)
                        .sorted((a, b) -> b.compareTo(a))
                        .forEach(p -> {
                            try { Files.delete(p); } catch (IOException ignored) {}
                        });
            }
        } catch (IOException e) {
            log.warn("Failed to cleanup temp directory {}: {}", tempDir, e.getMessage());
        }
    }

    private Mono<Void> markTransferInProgress(UUID fileId) {
        return metadataRepository.updateTransferInProgress(
                fileId,
                TransferStatus.IN_PROGRESS,
                ProcessingStatus.TRANSFERRING
        );
    }

    private Mono<Void> persistTransferFailure(UUID fileId, String tenantId, String errorMessage, int attempts) {
        int retries = Math.max(0, attempts - 1);
        String safeMessage = errorMessage == null || errorMessage.isBlank() ? "Unknown PACS transfer error" : errorMessage;

        return metadataRepository.updateTransferFailure(
                        fileId,
                        TransferStatus.FAILED,
                        ProcessingStatus.TRANSFER_FAILED,
                        retries,
                        safeMessage)
                .then(safeAudit(
                        auditUseCase.logTransferFailure(fileId, tenantId, safeMessage, retries),
                        "transfer-failure audit for file " + fileId
                ));
    }

    private Mono<Void> cleanupTransferredFile(UUID fileId, Path filePath) {
        if (!deleteLocalAfterTransfer) {
            return Mono.empty();
        }

        return storagePort.deleteFile(filePath)
                .doOnSuccess(ignored -> log.info("Deleted staged local file for successful transfer {}", fileId))
                .onErrorResume(error -> {
                    log.warn("Failed to delete staged local file for {} after successful PACS transfer: {}",
                            fileId, error.getMessage(), error);
                    return Mono.empty();
                });
    }

    private String buildErrorMessage(Throwable error) {
        if (error == null) return "Unknown error";
        String message = error.getMessage();
        return (message == null || message.isBlank()) ? error.getClass().getSimpleName() : message;
    }

    private Mono<Void> safeAudit(Mono<Void> auditOperation, String description) {
        return auditOperation.onErrorResume(error -> {
            log.warn("Ignoring audit failure during {}: {}", description, error.getMessage(), error);
            return Mono.empty();
        });
    }
}
