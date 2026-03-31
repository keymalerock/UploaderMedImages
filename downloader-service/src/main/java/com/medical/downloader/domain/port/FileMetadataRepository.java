package com.medical.downloader.domain.port;

import com.medical.common.domain.exception.FileNotFoundException;
import com.medical.common.domain.exception.TenantAccessDeniedException;
import com.medical.common.domain.model.FileMetadata;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.UUID;

public interface FileMetadataRepository {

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
}
