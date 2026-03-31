package com.medical.uploader.infrastructure.persistence;

import com.medical.common.domain.model.FileMetadata;
import org.springframework.data.r2dbc.repository.Modifying;
import org.springframework.data.r2dbc.repository.Query;
import org.springframework.data.repository.reactive.ReactiveCrudRepository;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.UUID;

public interface SpringDataFileMetadataRepository extends ReactiveCrudRepository<FileMetadata, UUID> {

    @Query("SELECT * FROM file_metadata WHERE tenant_id = :tenantId ORDER BY uploaded_at DESC LIMIT :limit OFFSET :offset")
    Flux<FileMetadata> findByTenantIdPaged(String tenantId, int limit, long offset);

    Mono<FileMetadata> findByIdAndTenantId(UUID id, String tenantId);

    @Query("SELECT * FROM file_metadata WHERE processing_status IN ('UPLOADED', 'SCANNING', 'SCAN_PASSED', 'TRANSFERRING') AND updated_at < NOW() - INTERVAL '2 minutes' ORDER BY uploaded_at ASC")
    Flux<FileMetadata> findRecoverableProcessingCandidates();

    @Query("SELECT local_path FROM file_metadata WHERE local_path IS NOT NULL")
    Flux<String> findAllLocalPaths();

    @Modifying
    @Query("UPDATE file_metadata SET processing_status = :status, updated_at = NOW() WHERE id = :id")
    Mono<Integer> updateProcessingStatus(UUID id, String status);

    @Modifying
    @Query("UPDATE file_metadata SET processing_status = :newStatus, updated_at = NOW() " +
            "WHERE id = :id AND processing_status = :expectedStatus")
    Mono<Integer> claimForProcessing(UUID id, String expectedStatus, String newStatus);

    @Modifying
    @Query("UPDATE file_metadata SET scan_status = :scanStatus, processing_status = :processingStatus, updated_at = NOW() " +
            "WHERE id = :id AND processing_status = 'SCANNING'")
    Mono<Integer> updateScanStatus(UUID id, String scanStatus, String processingStatus);

    @Modifying
    @Query("UPDATE file_metadata SET transfer_status = :transferStatus, processing_status = :processingStatus, updated_at = NOW() " +
            "WHERE id = :id AND processing_status IN ('SCAN_PASSED', 'TRANSFERRING')")
    Mono<Integer> updateTransferInProgress(UUID id, String transferStatus, String processingStatus);

    @Modifying
    @Query("UPDATE file_metadata SET transfer_status = :transferStatus, processing_status = :processingStatus, " +
            "pacs_object_key = :objectKey, error_message = NULL, updated_at = NOW() " +
            "WHERE id = :id AND processing_status = 'TRANSFERRING'")
    Mono<Integer> updateTransferStatus(UUID id, String transferStatus, String processingStatus, String objectKey);

    @Modifying
    @Query("UPDATE file_metadata SET transfer_status = :transferStatus, processing_status = :processingStatus, " +
            "pacs_object_key = NULL, retry_count = :retryCount, error_message = :errorMessage, updated_at = NOW() " +
            "WHERE id = :id AND processing_status IN ('TRANSFERRING', 'SCAN_PASSED')")
    Mono<Integer> updateTransferFailure(UUID id, String transferStatus, String processingStatus,
                                        Integer retryCount, String errorMessage);
}
