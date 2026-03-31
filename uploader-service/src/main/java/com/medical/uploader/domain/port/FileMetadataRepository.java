package com.medical.uploader.domain.port;

import com.medical.common.domain.exception.FileNotFoundException;
import com.medical.common.domain.exception.TenantAccessDeniedException;
import com.medical.common.domain.model.FileMetadata;
import com.medical.common.domain.model.ProcessingStatus;
import com.medical.common.domain.model.ScanStatus;
import com.medical.common.domain.model.TransferStatus;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.UUID;

public interface FileMetadataRepository {

    Mono<FileMetadata> save(FileMetadata metadata);

    Mono<FileMetadata> findById(UUID id);

    Mono<FileMetadata> findByIdAndTenantId(UUID id, String tenantId);

    default Mono<FileMetadata> findByIdForTenant(UUID id, String tenantId) {
        return findByIdAndTenantId(id, tenantId)
                .switchIfEmpty(Mono.defer(() ->
                        findById(id)
                                .flatMap(existing -> Mono.<FileMetadata>error(
                                        new TenantAccessDeniedException(tenantId, id.toString())))
                                .switchIfEmpty(Mono.error(new FileNotFoundException(id.toString())))
                ));
    }

    Flux<FileMetadata> findByTenantId(String tenantId, int limit, long offset);

    Flux<FileMetadata> findRecoverableProcessingCandidates();

    Flux<String> findAllLocalPaths();

    Mono<Void> updateProcessingStatus(UUID id, ProcessingStatus status);

    Mono<Boolean> claimForProcessing(UUID id, ProcessingStatus expectedStatus, ProcessingStatus newStatus);

    Mono<Void> updateScanStatus(UUID id, ScanStatus scanStatus, ProcessingStatus processingStatus);

    Mono<Void> updateTransferInProgress(UUID id, TransferStatus transferStatus, ProcessingStatus processingStatus);

    Mono<Void> updateTransferSuccess(UUID id, TransferStatus transferStatus, ProcessingStatus processingStatus, String objectKey);

    Mono<Void> updateTransferFailure(UUID id, TransferStatus transferStatus, ProcessingStatus processingStatus,
                                     int retryCount, String errorMessage);
}
