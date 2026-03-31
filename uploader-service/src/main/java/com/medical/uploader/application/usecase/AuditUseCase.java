package com.medical.uploader.application.usecase;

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

    public Mono<Void> logUpload(UUID fileId, String tenantId, String filename, String performedBy) {
        return logAction(fileId, tenantId, "UPLOAD", "File uploaded: " + filename, performedBy).then();
    }

    public Mono<Void> logScanResult(UUID fileId, String tenantId, String scanResult) {
        return logAction(fileId, tenantId, "VIRUS_SCAN", "Scan result: " + scanResult, "SYSTEM").then();
    }

    public Mono<Void> logTransferSuccess(UUID fileId, String tenantId, String objectKey) {
        return logAction(fileId, tenantId, "PACS_TRANSFER", "Transferred to PACS: " + objectKey, "SYSTEM").then();
    }

    public Mono<Void> logTransferFailure(UUID fileId, String tenantId, String error, int retries) {
        return logAction(fileId, tenantId, "PACS_TRANSFER_FAILED",
                "Transfer failed after " + retries + " retries: " + error, "SYSTEM").then();
    }

    public Flux<AuditLog> getAuditTrail(UUID fileId) {
        return repository.findByFileIdOrderByCreatedAtAsc(fileId);
    }
}
