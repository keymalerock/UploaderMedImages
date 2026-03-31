package com.medical.uploader.infrastructure.persistence;

import com.medical.common.domain.model.FileMetadata;
import com.medical.common.domain.model.ProcessingStatus;
import com.medical.common.domain.model.ScanStatus;
import com.medical.common.domain.model.TransferStatus;
import com.medical.uploader.domain.port.FileMetadataRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Repository;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.UUID;

@Repository
public class R2dbcFileMetadataRepository implements FileMetadataRepository {

    private static final Logger log = LoggerFactory.getLogger(R2dbcFileMetadataRepository.class);

    private final SpringDataFileMetadataRepository delegate;

    public R2dbcFileMetadataRepository(SpringDataFileMetadataRepository delegate) {
        this.delegate = delegate;
    }

    @Override
    public Mono<FileMetadata> save(FileMetadata metadata) {
        return delegate.save(metadata);
    }

    @Override
    public Mono<FileMetadata> findById(UUID id) {
        return delegate.findById(id);
    }

    @Override
    public Mono<FileMetadata> findByIdAndTenantId(UUID id, String tenantId) {
        return delegate.findByIdAndTenantId(id, tenantId);
    }

    @Override
    public Flux<FileMetadata> findByTenantId(String tenantId, int limit, long offset) {
        return delegate.findByTenantIdPaged(tenantId, limit, offset);
    }

    @Override
    public Flux<FileMetadata> findRecoverableProcessingCandidates() {
        return delegate.findRecoverableProcessingCandidates();
    }

    @Override
    public Flux<String> findAllLocalPaths() {
        return delegate.findAllLocalPaths();
    }

    @Override
    public Mono<Void> updateProcessingStatus(UUID id, ProcessingStatus status) {
        return requireSingleRowUpdated(delegate.updateProcessingStatus(id, status.name()), id, "update processing status");
    }

    @Override
    public Mono<Boolean> claimForProcessing(UUID id, ProcessingStatus expectedStatus, ProcessingStatus newStatus) {
        return delegate.claimForProcessing(id, expectedStatus.name(), newStatus.name())
                .map(rows -> rows != null && rows == 1);
    }

    @Override
    public Mono<Void> updateScanStatus(UUID id, ScanStatus scanStatus, ProcessingStatus processingStatus) {
        return requireStatusGuardedUpdate(
                delegate.updateScanStatus(id, scanStatus.name(), processingStatus.name()),
                id,
                "update scan status"
        );
    }

    @Override
    public Mono<Void> updateTransferInProgress(UUID id, TransferStatus transferStatus,
                                               ProcessingStatus processingStatus) {
        return requireStatusGuardedUpdate(
                delegate.updateTransferInProgress(id, transferStatus.name(), processingStatus.name()),
                id,
                "mark transfer in progress"
        );
    }

    @Override
    public Mono<Void> updateTransferSuccess(UUID id, TransferStatus transferStatus,
                                             ProcessingStatus processingStatus, String objectKey) {
        return requireStatusGuardedUpdate(
                delegate.updateTransferStatus(id, transferStatus.name(), processingStatus.name(), objectKey),
                id,
                "mark transfer success"
        );
    }

    @Override
    public Mono<Void> updateTransferFailure(UUID id, TransferStatus transferStatus,
                                             ProcessingStatus processingStatus,
                                             int retryCount, String errorMessage) {
        return requireStatusGuardedUpdate(
                delegate.updateTransferFailure(id, transferStatus.name(), processingStatus.name(), retryCount, errorMessage),
                id,
                "mark transfer failure"
        );
    }

    private Mono<Void> requireSingleRowUpdated(Mono<Integer> updateResult, UUID id, String operation) {
        return updateResult.flatMap(updatedRows -> {
            if (updatedRows != null && updatedRows == 1) {
                return Mono.empty();
            }

            return Mono.error(new IllegalStateException(
                    "Failed to " + operation + " for file " + id + ": expected 1 updated row but got " + updatedRows
            ));
        });
    }

    private Mono<Void> requireStatusGuardedUpdate(Mono<Integer> updateResult, UUID id, String operation) {
        return updateResult.flatMap(updatedRows -> {
            if (updatedRows != null && updatedRows == 1) {
                return Mono.<Void>empty();
            }

            log.warn("Lost status transition race for file {} during '{}' (0 rows updated — another instance won)",
                    id, operation);
            return Mono.<Void>empty();
        });
    }
}
