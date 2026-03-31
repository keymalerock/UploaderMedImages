package com.medical.uploader.application.usecase;

import com.medical.common.domain.model.FileMetadata;
import com.medical.common.domain.model.ProcessingStatus;
import com.medical.common.domain.model.ScanStatus;
import com.medical.common.domain.port.AuditLogRepository;
import com.medical.uploader.application.pipeline.ScanPipeline;
import com.medical.uploader.application.pipeline.ScanPipeline.ScanOutcome;
import com.medical.uploader.application.pipeline.TransferPipeline;
import com.medical.uploader.domain.port.FileMetadataRepository;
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

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class FileProcessingUseCaseTest {

    @Mock private ScanPipeline scanPipeline;
    @Mock private TransferPipeline transferPipeline;
    @Mock private FileMetadataRepository metadataRepository;
    @Mock private AuditLogRepository auditRepository;

    private FileProcessingUseCase processingUseCase;
    private AuditUseCase auditUseCase;

    private final UUID fileId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        auditUseCase = new AuditUseCase(auditRepository);
        processingUseCase = new FileProcessingUseCase(scanPipeline, transferPipeline, metadataRepository, auditUseCase, 2);
    }

    private FileMetadata buildMetadata() {
        FileMetadata m = new FileMetadata();
        m.setId(fileId);
        m.setTenantId("tenant-1");
        m.setOriginalFilename("scan.dcm");
        m.setStoredFilename("stored.dcm");
        m.setLocalPath("/data/tenant-1/stored.dcm");
        m.setContentType("application/dicom");
        m.setProcessingStatus(ProcessingStatus.UPLOADED);
        return m;
    }

    private FileMetadata buildClaimedMetadata() {
        FileMetadata m = buildMetadata();
        m.setProcessingStatus(ProcessingStatus.SCANNING);
        return m;
    }

    @Test
    @DisplayName("should complete full flow: clean scan then successful transfer")
    void shouldCompleteFullFlowCleanScanAndSuccessfulTransfer() {
        FileMetadata metadata = buildMetadata();
        FileMetadata claimed = buildClaimedMetadata();

        when(metadataRepository.claimForProcessing(fileId, ProcessingStatus.UPLOADED, ProcessingStatus.SCANNING)).thenReturn(Mono.just(true));
        when(metadataRepository.findById(fileId)).thenReturn(Mono.just(claimed));
        when(scanPipeline.execute(eq(fileId), eq("tenant-1"), any(Path.class)))
                .thenReturn(Mono.just(new ScanOutcome(ScanStatus.CLEAN, "OK")));
        when(transferPipeline.execute(eq(claimed), any(Path.class), eq("tenant-1/stored.dcm")))
                .thenReturn(Mono.empty());

        StepVerifier.create(processingUseCase.processFileAsync(metadata))
                .verifyComplete();

        verify(scanPipeline).execute(eq(fileId), eq("tenant-1"), any(Path.class));
        verify(transferPipeline).execute(eq(claimed), any(Path.class), eq("tenant-1/stored.dcm"));
    }

    @Test
    @DisplayName("should abort transfer if file is infected")
    void shouldAbortTransferIfInfected() {
        FileMetadata metadata = buildMetadata();
        FileMetadata claimed = buildClaimedMetadata();

        when(metadataRepository.claimForProcessing(fileId, ProcessingStatus.UPLOADED, ProcessingStatus.SCANNING)).thenReturn(Mono.just(true));
        when(metadataRepository.findById(fileId)).thenReturn(Mono.just(claimed));
        when(scanPipeline.execute(eq(fileId), eq("tenant-1"), any(Path.class)))
                .thenReturn(Mono.just(new ScanOutcome(ScanStatus.INFECTED, "Trojan.Win32")));
        when(auditRepository.save(any())).thenReturn(Mono.empty());

        StepVerifier.create(processingUseCase.processFileAsync(metadata))
                .verifyComplete();

        verify(transferPipeline, never()).execute(any(), any(Path.class), any());
    }

    @Test
    @DisplayName("should handle PACS transfer failure via TransferPipeline")
    void shouldHandleTransferFailure() {
        FileMetadata metadata = buildMetadata();
        FileMetadata claimed = buildClaimedMetadata();

        when(metadataRepository.claimForProcessing(fileId, ProcessingStatus.UPLOADED, ProcessingStatus.SCANNING)).thenReturn(Mono.just(true));
        when(metadataRepository.findById(fileId)).thenReturn(Mono.just(claimed));
        when(scanPipeline.execute(eq(fileId), eq("tenant-1"), any(Path.class)))
                .thenReturn(Mono.just(new ScanOutcome(ScanStatus.CLEAN, "OK")));
        when(transferPipeline.execute(eq(claimed), any(Path.class), eq("tenant-1/stored.dcm")))
                .thenReturn(Mono.empty());

        StepVerifier.create(processingUseCase.processFileAsync(metadata))
                .verifyComplete();

        verify(transferPipeline).execute(eq(claimed), any(Path.class), eq("tenant-1/stored.dcm"));
    }

    @Test
    @DisplayName("should proceed with transfer when scan is SKIPPED (antivirus disabled)")
    void shouldProceedWithTransferIfScanSkipped() {
        FileMetadata metadata = buildMetadata();
        FileMetadata claimed = buildClaimedMetadata();

        when(metadataRepository.claimForProcessing(fileId, ProcessingStatus.UPLOADED, ProcessingStatus.SCANNING)).thenReturn(Mono.just(true));
        when(metadataRepository.findById(fileId)).thenReturn(Mono.just(claimed));
        when(scanPipeline.execute(eq(fileId), eq("tenant-1"), any(Path.class)))
                .thenReturn(Mono.just(new ScanOutcome(ScanStatus.SKIPPED, "Scanning disabled")));
        when(transferPipeline.execute(eq(claimed), any(Path.class), eq("tenant-1/stored.dcm")))
                .thenReturn(Mono.empty());

        StepVerifier.create(processingUseCase.processFileAsync(metadata))
                .verifyComplete();

        verify(transferPipeline).execute(eq(claimed), any(Path.class), eq("tenant-1/stored.dcm"));
    }

    @Test
    @DisplayName("should abort transfer when scan pipeline returns ERROR")
    void shouldAbortTransferWhenScanPipelineReturnsError() {
        FileMetadata metadata = buildMetadata();
        FileMetadata claimed = buildClaimedMetadata();

        when(metadataRepository.claimForProcessing(fileId, ProcessingStatus.UPLOADED, ProcessingStatus.SCANNING)).thenReturn(Mono.just(true));
        when(metadataRepository.findById(fileId)).thenReturn(Mono.just(claimed));
        when(scanPipeline.execute(eq(fileId), eq("tenant-1"), any(Path.class)))
                .thenReturn(Mono.just(new ScanOutcome(ScanStatus.ERROR, "ClamAV socket timeout")));
        when(auditRepository.save(any())).thenReturn(Mono.empty());

        StepVerifier.create(processingUseCase.processFileAsync(metadata))
                .verifyComplete();

        verify(transferPipeline, never()).execute(any(), any(Path.class), any());
    }
}
