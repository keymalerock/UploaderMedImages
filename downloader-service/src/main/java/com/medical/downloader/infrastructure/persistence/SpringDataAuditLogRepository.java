package com.medical.downloader.infrastructure.persistence;

import com.medical.common.domain.model.AuditLog;
import org.springframework.data.repository.reactive.ReactiveCrudRepository;
import reactor.core.publisher.Flux;

import java.util.UUID;

public interface SpringDataAuditLogRepository extends ReactiveCrudRepository<AuditLog, UUID> {

    Flux<AuditLog> findByFileIdOrderByCreatedAtAsc(UUID fileId);
}
