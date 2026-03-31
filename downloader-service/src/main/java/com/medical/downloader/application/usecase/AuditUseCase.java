package com.medical.downloader.application.usecase;

import com.medical.common.domain.model.AuditLog;
import com.medical.common.domain.port.AuditLogRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.UUID;

@Service
public class AuditUseCase {

    private static final Logger log = LoggerFactory.getLogger(AuditUseCase.class);

    private final AuditLogRepository repository;

    public AuditUseCase(AuditLogRepository repository) {
        this.repository = repository;
    }

    public Mono<AuditLog> logAction(UUID fileId, String tenantId, String action, String details, String performedBy) {
        AuditLog auditLog = AuditLog.of(fileId, tenantId, action, details, performedBy);
        log.info("AUDIT [tenant={}] [file={}] [action={}] {}", tenantId, fileId, action, details);
        return repository.save(auditLog);
    }

    public Mono<AuditLog> logStudyAction(String studyUid, String tenantId, String action, String details, String performedBy) {
        AuditLog auditLog = AuditLog.forStudy(studyUid, tenantId, action, details, performedBy);
        log.info("AUDIT [tenant={}] [study={}] [action={}] {}", tenantId, studyUid, action, details);
        return repository.save(auditLog);
    }

    public Mono<Void> logDownload(UUID fileId, String tenantId, String performedBy) {
        return logAction(fileId, tenantId, "DOWNLOAD", "File downloaded", performedBy).then();
    }

    public Mono<Void> logPacsDownload(String tenantId, String studyUid, String performedBy) {
        return logStudyAction(studyUid, tenantId, "PACS_DOWNLOAD",
                "Study downloaded via PACS: " + studyUid, performedBy).then();
    }

    public Flux<AuditLog> getAuditTrail(UUID fileId) {
        return repository.findByFileIdOrderByCreatedAtAsc(fileId);
    }
}
