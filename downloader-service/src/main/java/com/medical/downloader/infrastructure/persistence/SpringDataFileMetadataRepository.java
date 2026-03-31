package com.medical.downloader.infrastructure.persistence;

import com.medical.common.domain.model.FileMetadata;
import org.springframework.data.repository.reactive.ReactiveCrudRepository;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.UUID;

public interface SpringDataFileMetadataRepository extends ReactiveCrudRepository<FileMetadata, UUID> {

    Mono<FileMetadata> findByIdAndTenantId(UUID id, String tenantId);

    @org.springframework.data.r2dbc.repository.Query(
            "SELECT * FROM file_metadata WHERE tenant_id = :tenantId ORDER BY uploaded_at DESC LIMIT :limit OFFSET :offset")
    Flux<FileMetadata> findByTenantIdPaged(String tenantId, int limit, long offset);
}
