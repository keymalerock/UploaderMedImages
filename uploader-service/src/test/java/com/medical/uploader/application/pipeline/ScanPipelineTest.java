package com.medical.uploader.application.pipeline;

import com.medical.common.domain.model.ProcessingStatus;
import com.medical.common.domain.model.ScanStatus;
import com.medical.common.domain.port.AuditLogRepository;
import com.medical.uploader.application.usecase.AuditUseCase;
import com.medical.uploader.domain.port.FileMetadataRepository;
import com.medical.uploader.domain.port.VirusScanPort;
import com.medical.uploader.domain.port.VirusScanPort.ScanResult;
import com.medical.uploader.infrastructure.metrics.UploadMetrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.nio.file.Path;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ScanPipelineTest {

    @Mock private VirusScanPort virusScanPort;
    @Mock private FileMetadataRepository metadataRepository;
    @Mock private AuditLogRepository auditLogRepository;

    private ScanPipeline scanPipeline;

    private final UUID fileId = UUID.randomUUID();
    private final String tenantId = "tenant-1";
    private final Path filePath = Path.of("/data/tenant-1/test.dcm");

    @BeforeEach
    void setUp() {
        AuditUseCase auditUseCase = new AuditUseCase(auditLogRepository);
        UploadMetrics uploadMetrics = new UploadMetrics(new SimpleMeterRegistry());
        scanPipeline = new ScanPipeline(virusScanPort, metadataRepository, auditUseCase, uploadMetrics);
    }

    @Test
    @DisplayName("should return CLEAN outcome and persist scan status")
    void shouldReturnCleanOutcome() {
        when(virusScanPort.scan(filePath)).thenReturn(Mono.just(new ScanResult(ScanStatus.CLEAN, "OK")));
        when(metadataRepository.updateScanStatus(fileId, ScanStatus.CLEAN, ProcessingStatus.SCAN_PASSED)).thenReturn(Mono.empty());
        when(auditLogRepository.save(any())).thenReturn(Mono.empty());

        StepVerifier.create(scanPipeline.execute(fileId, tenantId, filePath))
                .assertNext(outcome -> {
                    assertThat(outcome.status()).isEqualTo(ScanStatus.CLEAN);
                    assertThat(outcome.shouldAbortTransfer()).isFalse();
                })
                .verifyComplete();

        verify(metadataRepository).updateScanStatus(fileId, ScanStatus.CLEAN, ProcessingStatus.SCAN_PASSED);
    }

    @Test
    @DisplayName("should return INFECTED outcome and mark scan failed")
    void shouldReturnInfectedOutcome() {
        when(virusScanPort.scan(filePath)).thenReturn(Mono.just(new ScanResult(ScanStatus.INFECTED, "Trojan.Win32")));
        when(metadataRepository.updateScanStatus(fileId, ScanStatus.INFECTED, ProcessingStatus.SCAN_FAILED)).thenReturn(Mono.empty());
        when(auditLogRepository.save(any())).thenReturn(Mono.empty());

        StepVerifier.create(scanPipeline.execute(fileId, tenantId, filePath))
                .assertNext(outcome -> {
                    assertThat(outcome.status()).isEqualTo(ScanStatus.INFECTED);
                    assertThat(outcome.shouldAbortTransfer()).isTrue();
                })
                .verifyComplete();
    }

    @Test
    @DisplayName("should return ERROR outcome when scan port throws")
    void shouldReturnErrorOutcomeOnScanFailure() {
        when(virusScanPort.scan(filePath)).thenReturn(Mono.error(new RuntimeException("ClamAV timeout")));
        when(metadataRepository.updateScanStatus(fileId, ScanStatus.ERROR, ProcessingStatus.SCAN_FAILED)).thenReturn(Mono.empty());
        when(auditLogRepository.save(any())).thenReturn(Mono.empty());

        StepVerifier.create(scanPipeline.execute(fileId, tenantId, filePath))
                .assertNext(outcome -> {
                    assertThat(outcome.status()).isEqualTo(ScanStatus.ERROR);
                    assertThat(outcome.shouldAbortTransfer()).isTrue();
                    assertThat(outcome.message()).contains("ClamAV timeout");
                })
                .verifyComplete();
    }

    @Test
    @DisplayName("should return SKIPPED outcome when antivirus is disabled")
    void shouldReturnSkippedOutcome() {
        when(virusScanPort.scan(filePath)).thenReturn(Mono.just(new ScanResult(ScanStatus.SKIPPED, "Disabled")));
        when(metadataRepository.updateScanStatus(fileId, ScanStatus.SKIPPED, ProcessingStatus.SCAN_PASSED)).thenReturn(Mono.empty());
        when(auditLogRepository.save(any())).thenReturn(Mono.empty());

        StepVerifier.create(scanPipeline.execute(fileId, tenantId, filePath))
                .assertNext(outcome -> {
                    assertThat(outcome.status()).isEqualTo(ScanStatus.SKIPPED);
                    assertThat(outcome.shouldAbortTransfer()).isFalse();
                })
                .verifyComplete();
    }
}
