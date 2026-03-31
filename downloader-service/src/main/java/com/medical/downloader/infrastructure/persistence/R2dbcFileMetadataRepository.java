package com.medical.downloader.infrastructure.persistence;

import com.medical.common.domain.model.FileMetadata;
import com.medical.downloader.domain.port.FileMetadataRepository;
import org.springframework.stereotype.Repository;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.UUID;

@Repository
public class R2dbcFileMetadataRepository implements FileMetadataRepository {

    private final SpringDataFileMetadataRepository delegate;

    public R2dbcFileMetadataRepository(SpringDataFileMetadataRepository delegate) {
        this.delegate = delegate;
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
}
