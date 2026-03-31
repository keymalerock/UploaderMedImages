package com.medical.uploader.application.usecase;

import com.medical.common.domain.exception.FileValidationException;
import com.medical.common.domain.model.FileMetadata;
import com.medical.common.domain.model.ScanStatus;
import com.medical.common.domain.port.AuditLogRepository;
import com.medical.uploader.application.pipeline.ScanPipeline;
import com.medical.uploader.application.pipeline.TransferPipeline;
import com.medical.uploader.domain.port.FileMetadataRepository;
import com.medical.uploader.domain.port.FileStoragePort;
import com.medical.uploader.domain.port.FileStoragePort.StorageResult;
import com.medical.uploader.domain.port.PacsTransferPort;
import com.medical.uploader.domain.port.PacsTransferPort.TransferResult;
import com.medical.uploader.domain.port.VirusScanPort;
import com.medical.uploader.domain.port.VirusScanPort.ScanResult;
import com.medical.uploader.infrastructure.metrics.UploadMetrics;
import com.medical.uploader.application.service.ZipService;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.nio.file.Path;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class UploadFileUseCaseTest {

    @Mock private FileStoragePort storagePort;
    @Mock private FileMetadataRepository metadataRepository;
    @Mock private AuditLogRepository auditRepository;
    @Mock private PacsTransferPort pacsTransferPort;
    @Mock private VirusScanPort virusScanPort;
    @Mock private ZipService zipService;

    private UploadFileUseCase uploadFileUseCase;

    private static final Flux<byte[]> DUMMY_CONTENT = Flux.just("test content".getBytes());
    private static final String CONTENT_TYPE = "application/octet-stream";

    @BeforeEach
    void setUp() {
        FileValidationUseCase validationUseCase = new FileValidationUseCase();
        AuditUseCase auditUseCase = new AuditUseCase(auditRepository);
        UploadMetrics uploadMetrics = new UploadMetrics(new SimpleMeterRegistry());
        ScanPipeline scanPipeline = new ScanPipeline(virusScanPort, metadataRepository, auditUseCase, uploadMetrics);
        TransferPipeline transferPipeline = new TransferPipeline(pacsTransferPort, metadataRepository, auditUseCase, storagePort, true, uploadMetrics, zipService, "s3");
        FileProcessingUseCase processingUseCase = new FileProcessingUseCase(
                scanPipeline, transferPipeline, metadataRepository, auditUseCase, 2);

        uploadFileUseCase = new UploadFileUseCase(
                validationUseCase, storagePort, metadataRepository, auditUseCase, processingUseCase, uploadMetrics);

        // Default stubs for async processing (fire-and-forget triggered after upload).
        // Without these stubs, processFileAsync would fail with NPE during assembly.
        lenient().when(metadataRepository.findById(any())).thenAnswer(invocation -> {
            UUID id = invocation.getArgument(0);
            FileMetadata m = savedMetadata();
            m.setId(id);
            return Mono.just(m);
        });
        lenient().when(metadataRepository.updateProcessingStatus(any(), any())).thenReturn(Mono.empty());
        lenient().when(metadataRepository.updateScanStatus(any(), any(), any())).thenReturn(Mono.empty());
        lenient().when(metadataRepository.updateTransferInProgress(any(), any(), any())).thenReturn(Mono.empty());
        lenient().when(metadataRepository.updateTransferSuccess(any(), any(), any(), any())).thenReturn(Mono.empty());
        lenient().when(metadataRepository.updateTransferFailure(any(), any(), any(), anyInt(), any())).thenReturn(Mono.empty());
        lenient().when(virusScanPort.scan(any())).thenReturn(Mono.just(new ScanResult(ScanStatus.CLEAN, "OK")));
        lenient().when(pacsTransferPort.transferWithRetry(any(), any(), any()))
                .thenReturn(Mono.just(new TransferResult(true, "pacs/key", 1, null)));
    }

    private FileMetadata savedMetadata() {
        FileMetadata m = FileMetadata.createNew(
                "tenant-1", "scan.dcm", "application/octet-stream",
                "stored.dcm", "/tmp/stored.dcm", 1024L, "abc123", "user-1");
        m.setId(UUID.randomUUID());
        return m;
    }

    @Test
    @DisplayName("should complete successful upload with full pipeline")
    void shouldCompleteSuccessfulUpload() {
        StorageResult storageResult = new StorageResult("stored.dcm", "/tmp/stored.dcm", 1024L, "abc123");
        FileMetadata metadata = savedMetadata();

        when(storagePort.storeFile(any(), any(), any())).thenReturn(Mono.just(storageResult));
        when(metadataRepository.save(any(FileMetadata.class))).thenReturn(Mono.just(metadata));
        when(auditRepository.save(any())).thenReturn(Mono.empty());

        StepVerifier.create(uploadFileUseCase.execute(DUMMY_CONTENT, "scan.dcm", CONTENT_TYPE, "tenant-1", "user-1"))
                .assertNext(result -> {
                    assertThat(result.getTenantId()).isEqualTo("tenant-1");
                    assertThat(result.getOriginalFilename()).isEqualTo("scan.dcm");
                })
                .verifyComplete();

        verify(metadataRepository).save(any(FileMetadata.class));
        verify(auditRepository, atLeastOnce()).save(any());
    }

    @Test
    @DisplayName("should propagate validation error without storing file")
    void shouldPropagateValidationError() {
        StepVerifier.create(uploadFileUseCase.execute(DUMMY_CONTENT, "malware.exe", CONTENT_TYPE, "tenant-1", "user-1"))
                .expectError(FileValidationException.class)
                .verify();

        verify(storagePort, never()).storeFile(any(), any(), any());
        verify(metadataRepository, never()).save(any());
    }

    @Test
    @DisplayName("should cleanup stored file when DB save fails")
    void shouldCleanupFileOnDbSaveFailure() {
        StorageResult storageResult = new StorageResult("stored.dcm", "/tmp/stored.dcm", 1024L, "abc123");

        when(storagePort.storeFile(any(), any(), any())).thenReturn(Mono.just(storageResult));
        when(metadataRepository.save(any())).thenReturn(Mono.error(new RuntimeException("DB connection lost")));
        when(storagePort.deleteFile(Path.of("/tmp/stored.dcm"))).thenReturn(Mono.empty());

        StepVerifier.create(uploadFileUseCase.execute(DUMMY_CONTENT, "scan.dcm", CONTENT_TYPE, "tenant-1", "user-1"))
                .expectError(RuntimeException.class)
                .verify();

        verify(storagePort).deleteFile(Path.of("/tmp/stored.dcm"));
    }

    @Test
    @DisplayName("should reject zero-size file after storage")
    void shouldRejectZeroSizeAfterStorage() {
        StorageResult storageResult = new StorageResult("stored.dcm", "/tmp/stored.dcm", 0L, "e3b0c4");

        when(storagePort.storeFile(any(), any(), any())).thenReturn(Mono.just(storageResult));
        when(storagePort.deleteFile(Path.of("/tmp/stored.dcm"))).thenReturn(Mono.empty());

        StepVerifier.create(uploadFileUseCase.execute(DUMMY_CONTENT, "empty.dcm", CONTENT_TYPE, "tenant-1", "user-1"))
                .expectError(FileValidationException.class)
                .verify();

        verify(storagePort).deleteFile(Path.of("/tmp/stored.dcm"));
    }

    @Test
    @DisplayName("should build metadata correctly from StorageResult")
    void shouldBuildMetadataCorrectly() {
        StorageResult storageResult = new StorageResult("uuid_report.pdf", "/data/t1/uuid_report.pdf", 2048L, "sha256hash");
        FileMetadata metadata = savedMetadata();

        when(storagePort.storeFile(any(), any(), any())).thenReturn(Mono.just(storageResult));
        when(metadataRepository.save(any(FileMetadata.class))).thenReturn(Mono.just(metadata));
        when(auditRepository.save(any())).thenReturn(Mono.empty());

        ArgumentCaptor<FileMetadata> captor = ArgumentCaptor.forClass(FileMetadata.class);

        StepVerifier.create(uploadFileUseCase.execute(DUMMY_CONTENT, "report.pdf", CONTENT_TYPE, "tenant-1", "user-1"))
                .expectNextCount(1)
                .verifyComplete();

        verify(metadataRepository).save(captor.capture());
        FileMetadata captured = captor.getValue();
        assertThat(captured.getTenantId()).isEqualTo("tenant-1");
        assertThat(captured.getOriginalFilename()).isEqualTo("report.pdf");
        assertThat(captured.getStoredFilename()).isEqualTo("uuid_report.pdf");
        assertThat(captured.getLocalPath()).isEqualTo("/data/t1/uuid_report.pdf");
        assertThat(captured.getFileSize()).isEqualTo(2048L);
        assertThat(captured.getSha256Hash()).isEqualTo("sha256hash");
        assertThat(captured.getUploadedBy()).isEqualTo("user-1");
    }
}
