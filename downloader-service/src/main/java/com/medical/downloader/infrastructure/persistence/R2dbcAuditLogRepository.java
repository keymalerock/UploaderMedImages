package com.medical.downloader.infrastructure.persistence;

import com.medical.common.domain.model.AuditLog;
import com.medical.common.domain.port.AuditLogRepository;
import org.springframework.stereotype.Repository;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.UUID;

@Repository
public class R2dbcAuditLogRepository implements AuditLogRepository {

    private final SpringDataAuditLogRepository delegate;

    public R2dbcAuditLogRepository(SpringDataAuditLogRepository delegate) {
        this.delegate = delegate;
    }

    @Override
    public Mono<AuditLog> save(AuditLog auditLog) {
        return delegate.save(auditLog);
    }

    @Override
    public Flux<AuditLog> findByFileIdOrderByCreatedAtAsc(UUID fileId) {
        return delegate.findByFileIdOrderByCreatedAtAsc(fileId);
    }
}
