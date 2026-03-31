package com.medical.uploader.application.pipeline;

import com.medical.common.domain.model.ProcessingStatus;
import com.medical.common.domain.model.ScanStatus;
import com.medical.uploader.application.usecase.AuditUseCase;
import com.medical.uploader.domain.port.FileMetadataRepository;
import com.medical.uploader.domain.port.VirusScanPort;
import com.medical.uploader.infrastructure.metrics.UploadMetrics;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

@Component
public class ScanPipeline {

    private static final Logger log = LoggerFactory.getLogger(ScanPipeline.class);

    private final VirusScanPort virusScanPort;
    private final FileMetadataRepository metadataRepository;
    private final AuditUseCase auditUseCase;
    private final UploadMetrics uploadMetrics;

    public ScanPipeline(VirusScanPort virusScanPort,
                        FileMetadataRepository metadataRepository,
                        AuditUseCase auditUseCase,
                        UploadMetrics uploadMetrics) {
        this.virusScanPort = virusScanPort;
        this.metadataRepository = metadataRepository;
        this.auditUseCase = auditUseCase;
        this.uploadMetrics = uploadMetrics;
    }

    public record ScanOutcome(ScanStatus status, String message) {
        public boolean shouldAbortTransfer() {
            return status == ScanStatus.INFECTED || status == ScanStatus.ERROR;
        }
    }

    public Mono<ScanOutcome> execute(UUID fileId, String tenantId, Path filePath) {
        Instant scanStart = Instant.now();
        return scanFile(fileId, filePath)
                .doOnNext(r -> uploadMetrics.recordScanDuration(Duration.between(scanStart, Instant.now())))
                .flatMap(scanResult -> {
                    log.info("Scan result for {}: {} - {}", fileId, scanResult.status(), scanResult.message());

                    ProcessingStatus postScanStatus = resolvePostScanStatus(scanResult.status());
                    return metadataRepository.updateScanStatus(fileId, scanResult.status(), postScanStatus)
                            .then(safeAudit(
                                    auditUseCase.logScanResult(fileId, tenantId, scanResult.status().name()),
                                    "scan audit for file " + fileId
                            ))
                            .thenReturn(new ScanOutcome(scanResult.status(), scanResult.message()));
                });
    }

    private Mono<VirusScanPort.ScanResult> scanFile(UUID fileId, Path filePath) {
        return virusScanPort.scan(filePath)
                .onErrorResume(error -> {
                    log.error("Virus scan failed for file {}: {}", fileId, error.getMessage(), error);
                    return Mono.just(new VirusScanPort.ScanResult(
                            ScanStatus.ERROR,
                            "Scan error: " + (error.getMessage() != null ? error.getMessage() : error.getClass().getSimpleName())
                    ));
                });
    }

    private ProcessingStatus resolvePostScanStatus(ScanStatus scanStatus) {
        if (scanStatus == ScanStatus.CLEAN || scanStatus == ScanStatus.SKIPPED) {
            return ProcessingStatus.SCAN_PASSED;
        }
        return ProcessingStatus.SCAN_FAILED;
    }

    private Mono<Void> safeAudit(Mono<Void> auditOperation, String description) {
        return auditOperation.onErrorResume(error -> {
            log.warn("Ignoring audit failure during {}: {}", description, error.getMessage(), error);
            return Mono.empty();
        });
    }
}
