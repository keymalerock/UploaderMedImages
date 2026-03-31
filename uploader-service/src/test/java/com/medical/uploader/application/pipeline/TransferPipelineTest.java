package com.medical.uploader.application.pipeline;

import com.medical.common.domain.model.FileMetadata;
import com.medical.common.domain.model.ProcessingStatus;
import com.medical.common.domain.model.TransferStatus;
import com.medical.common.domain.port.AuditLogRepository;
import com.medical.uploader.application.usecase.AuditUseCase;
import com.medical.uploader.domain.port.FileMetadataRepository;
import com.medical.uploader.domain.port.FileStoragePort;
import com.medical.uploader.domain.port.PacsTransferPort;
import com.medical.uploader.domain.port.PacsTransferPort.TransferResult;
import com.medical.uploader.infrastructure.metrics.UploadMetrics;
import com.medical.uploader.application.service.ZipService;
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

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class TransferPipelineTest {

    @Mock private PacsTransferPort pacsTransferPort;
    @Mock private FileMetadataRepository metadataRepository;
    @Mock private AuditLogRepository auditLogRepository;
    @Mock private FileStoragePort storagePort;
    @Mock private ZipService zipService;

    private TransferPipeline transferPipeline;

    private final UUID fileId = UUID.randomUUID();
    private final String tenantId = "tenant-1";
    private final Path filePath = Path.of("/data/tenant-1/stored.dcm");
    private final String objectKey = "tenant-1/stored.dcm";

    @BeforeEach
    void setUp() {
        AuditUseCase auditUseCase = new AuditUseCase(auditLogRepository);
        UploadMetrics uploadMetrics = new UploadMetrics(new SimpleMeterRegistry());
        transferPipeline = new TransferPipeline(pacsTransferPort, metadataRepository, auditUseCase, storagePort, true, uploadMetrics, zipService, "s3", 8);
    }

    private FileMetadata buildMetadata() {
        FileMetadata m = new FileMetadata();
        m.setId(fileId);
        m.setTenantId(tenantId);
        m.setStoredFilename("stored.dcm");
        m.setLocalPath("/data/tenant-1/stored.dcm");
        m.setContentType("application/dicom");
        m.setProcessingStatus(ProcessingStatus.SCAN_PASSED);
        return m;
    }

    @Test
    @DisplayName("should complete transfer and cleanup local file on success")
    void shouldCompleteTransferAndCleanup() {
        FileMetadata metadata = buildMetadata();

        when(metadataRepository.updateTransferInProgress(fileId, TransferStatus.IN_PROGRESS, ProcessingStatus.TRANSFERRING))
                .thenReturn(Mono.empty());
        when(pacsTransferPort.transferWithRetry(filePath, objectKey, "application/dicom"))
                .thenReturn(Mono.just(new TransferResult(true, objectKey, 1, null)));
        when(metadataRepository.updateTransferSuccess(fileId, TransferStatus.COMPLETED, ProcessingStatus.TRANSFERRED, objectKey))
                .thenReturn(Mono.empty());
        when(auditLogRepository.save(any())).thenReturn(Mono.empty());
        when(storagePort.deleteFile(filePath)).thenReturn(Mono.empty());

        StepVerifier.create(transferPipeline.execute(metadata, filePath, objectKey))
                .verifyComplete();

        verify(metadataRepository).updateTransferSuccess(fileId, TransferStatus.COMPLETED, ProcessingStatus.TRANSFERRED, objectKey);
        verify(storagePort).deleteFile(filePath);
    }

    @Test
    @DisplayName("should persist transfer failure on unsuccessful result")
    void shouldPersistTransferFailure() {
        FileMetadata metadata = buildMetadata();

        when(metadataRepository.updateTransferInProgress(fileId, TransferStatus.IN_PROGRESS, ProcessingStatus.TRANSFERRING))
                .thenReturn(Mono.empty());
        when(pacsTransferPort.transferWithRetry(filePath, objectKey, "application/dicom"))
                .thenReturn(Mono.just(new TransferResult(false, null, 3, "Connection refused")));
        when(metadataRepository.updateTransferFailure(eq(fileId), eq(TransferStatus.FAILED), eq(ProcessingStatus.TRANSFER_FAILED), eq(2), eq("Connection refused")))
                .thenReturn(Mono.empty());
        when(auditLogRepository.save(any())).thenReturn(Mono.empty());

        StepVerifier.create(transferPipeline.execute(metadata, filePath, objectKey))
                .verifyComplete();

        verify(metadataRepository).updateTransferFailure(eq(fileId), eq(TransferStatus.FAILED), eq(ProcessingStatus.TRANSFER_FAILED), eq(2), eq("Connection refused"));
        verify(storagePort, never()).deleteFile(any());
    }

    @Test
    @DisplayName("should handle transfer port exception gracefully")
    void shouldHandleTransferException() {
        FileMetadata metadata = buildMetadata();

        when(metadataRepository.updateTransferInProgress(fileId, TransferStatus.IN_PROGRESS, ProcessingStatus.TRANSFERRING))
                .thenReturn(Mono.empty());
        when(pacsTransferPort.transferWithRetry(filePath, objectKey, "application/dicom"))
                .thenReturn(Mono.error(new RuntimeException("Network unreachable")));
        when(metadataRepository.updateTransferFailure(eq(fileId), eq(TransferStatus.FAILED), eq(ProcessingStatus.TRANSFER_FAILED), eq(0), eq("Network unreachable")))
                .thenReturn(Mono.empty());
        when(auditLogRepository.save(any())).thenReturn(Mono.empty());

        StepVerifier.create(transferPipeline.execute(metadata, filePath, objectKey))
                .verifyComplete();

        verify(storagePort, never()).deleteFile(any());
    }

    @Test
    @DisplayName("should not delete local file when deleteLocalAfterTransfer is false")
    void shouldNotDeleteLocalFileWhenDisabled() {
        AuditUseCase auditUseCase = new AuditUseCase(auditLogRepository);
        UploadMetrics uploadMetrics = new UploadMetrics(new SimpleMeterRegistry());
        TransferPipeline noDeletePipeline = new TransferPipeline(pacsTransferPort, metadataRepository, auditUseCase, storagePort, false, uploadMetrics, zipService, "s3", 8);
        FileMetadata metadata = buildMetadata();

        when(metadataRepository.updateTransferInProgress(fileId, TransferStatus.IN_PROGRESS, ProcessingStatus.TRANSFERRING))
                .thenReturn(Mono.empty());
        when(pacsTransferPort.transferWithRetry(filePath, objectKey, "application/dicom"))
                .thenReturn(Mono.just(new TransferResult(true, objectKey, 1, null)));
        when(metadataRepository.updateTransferSuccess(fileId, TransferStatus.COMPLETED, ProcessingStatus.TRANSFERRED, objectKey))
                .thenReturn(Mono.empty());
        when(auditLogRepository.save(any())).thenReturn(Mono.empty());

        StepVerifier.create(noDeletePipeline.execute(metadata, filePath, objectKey))
                .verifyComplete();

        verify(storagePort, never()).deleteFile(any());
    }
}
