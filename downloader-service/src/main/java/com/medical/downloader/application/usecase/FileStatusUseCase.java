package com.medical.downloader.application.usecase;

import com.medical.common.domain.model.AuditLog;
import com.medical.common.domain.model.FileMetadata;
import com.medical.downloader.domain.port.FileMetadataRepository;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.UUID;

@Service
public class FileStatusUseCase {

    private final FileMetadataRepository metadataRepository;
    private final AuditUseCase auditUseCase;

    public FileStatusUseCase(FileMetadataRepository metadataRepository, AuditUseCase auditUseCase) {
        this.metadataRepository = metadataRepository;
        this.auditUseCase = auditUseCase;
    }

    public Mono<FileMetadata> getFileStatus(UUID fileId, String tenantId) {
        return metadataRepository.findByIdForTenant(fileId, tenantId);
    }

    public Flux<FileMetadata> listFiles(String tenantId, int limit, long offset) {
        return metadataRepository.findByTenantId(tenantId, limit, offset);
    }

    public Flux<AuditLog> getAuditTrail(UUID fileId, String tenantId) {
        return metadataRepository.findByIdForTenant(fileId, tenantId)
                .thenMany(auditUseCase.getAuditTrail(fileId));
    }
}
