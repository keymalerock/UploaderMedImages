package com.medical.uploader.application.usecase;

import com.medical.common.domain.model.FileMetadata;
import com.medical.uploader.domain.port.FileMetadataRepository;
import com.medical.uploader.domain.port.FileStoragePort;
import com.medical.uploader.infrastructure.metrics.UploadMetrics;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.nio.file.Path;

@Service
public class UploadFileUseCase {

    private static final Logger log = LoggerFactory.getLogger(UploadFileUseCase.class);

    private final FileValidationUseCase validationUseCase;
    private final FileStoragePort storagePort;
    private final FileMetadataRepository metadataRepository;
    private final AuditUseCase auditUseCase;
    private final FileProcessingUseCase processingUseCase;
    private final UploadMetrics uploadMetrics;

    public UploadFileUseCase(FileValidationUseCase validationUseCase,
                             FileStoragePort storagePort,
                             FileMetadataRepository metadataRepository,
                             AuditUseCase auditUseCase,
                             FileProcessingUseCase processingUseCase,
                             UploadMetrics uploadMetrics) {
        this.validationUseCase = validationUseCase;
        this.storagePort = storagePort;
        this.metadataRepository = metadataRepository;
        this.auditUseCase = auditUseCase;
        this.processingUseCase = processingUseCase;
        this.uploadMetrics = uploadMetrics;
    }

    public Mono<FileMetadata> execute(Flux<byte[]> content, String filename, String contentType,
                                       String tenantId, String userId) {
        log.info("Upload request received: tenant={}, file={}, user={}", tenantId, filename, userId);

        return validationUseCase.validateFile(filename, contentType)
                .then(validationUseCase.validateMimeType(filename, contentType))
                .then(Mono.defer(() -> storagePort.storeFile(content, filename, tenantId)))
                .flatMap(storageResult -> {
                    FileMetadata metadata = FileMetadata.createNew(
                            tenantId, filename, contentType,
                            storageResult.storedFilename(), storageResult.localPath(),
                            storageResult.fileSize(), storageResult.sha256Hash(), userId);
                    return metadataRepository.save(metadata)
                            .onErrorResume(e -> {
                                log.error("Failed to persist metadata, cleaning up stored file: {}", storageResult.localPath(), e);
                                return storagePort.deleteFile(Path.of(storageResult.localPath()))
                                        .then(Mono.error(e));
                            });
                })
                .flatMap(metadata -> {
                    processingUseCase.submit(metadata);
                    return auditUseCase.logUpload(metadata.getId(), tenantId, metadata.getOriginalFilename(), userId)
                            .onErrorResume(error -> {
                                log.warn("Upload audit failed for file {}: {}", metadata.getId(), error.getMessage(), error);
                                return Mono.empty();
                            })
                            .thenReturn(metadata);
                })
                .doOnSuccess(m -> uploadMetrics.recordUploadSuccess())
                .doOnError(e -> uploadMetrics.recordUploadFailure());
    }
}
