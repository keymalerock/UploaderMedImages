package com.medical.downloader.application.usecase;

import com.medical.common.domain.exception.FileNotFoundException;
import com.medical.common.domain.exception.TenantAccessDeniedException;
import com.medical.common.domain.model.AuditLog;
import com.medical.common.domain.model.FileMetadata;
import com.medical.common.domain.model.ProcessingStatus;
import com.medical.common.domain.model.TransferStatus;
import com.medical.common.domain.port.AuditLogRepository;
import com.medical.downloader.domain.port.FileMetadataRepository;
import com.medical.downloader.domain.port.PacsTransferPort;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DownloadFileUseCaseTest {

    @Mock
    private FileMetadataRepository metadataRepository;

    @Mock
    private PacsTransferPort pacsTransferPort;

    @Mock
    private AuditLogRepository auditLogRepository;

    private DownloadFileUseCase downloadFileUseCase;

    private static final String TENANT_ID = "tenant-1";
    private static final String USER_ID = "user-1";

    @BeforeEach
    void setUp() {
        AuditUseCase auditUseCase = new AuditUseCase(auditLogRepository);
        downloadFileUseCase = new DownloadFileUseCase(metadataRepository, pacsTransferPort, auditUseCase);
    }

    @Test
    void shouldDownloadFileSuccessfully() {
        UUID fileId = UUID.randomUUID();
        FileMetadata metadata = createMetadata(fileId, TENANT_ID, TransferStatus.COMPLETED, "pacs/obj-key");
        byte[] fileContent = "DICOM-DATA".getBytes();

        when(metadataRepository.findByIdForTenant(fileId, TENANT_ID)).thenReturn(Mono.just(metadata));
        when(pacsTransferPort.fetchFile("pacs/obj-key")).thenReturn(Flux.just(fileContent));
        when(auditLogRepository.save(any())).thenAnswer(inv -> Mono.just(inv.getArgument(0, AuditLog.class)));

        StepVerifier.create(downloadFileUseCase.execute(fileId, TENANT_ID, USER_ID))
                .assertNext(result -> {
                    assertThat(result.metadata().getId()).isEqualTo(fileId);
                    assertThat(result.metadata().getPacsObjectKey()).isEqualTo("pacs/obj-key");
                })
                .verifyComplete();
    }

    @Test
    void shouldFailWhenFileNotTransferred() {
        UUID fileId = UUID.randomUUID();
        FileMetadata metadata = createMetadata(fileId, TENANT_ID, TransferStatus.IN_PROGRESS, null);

        when(metadataRepository.findByIdForTenant(fileId, TENANT_ID)).thenReturn(Mono.just(metadata));

        StepVerifier.create(downloadFileUseCase.execute(fileId, TENANT_ID, USER_ID))
                .expectError(FileNotFoundException.class)
                .verify();
    }

    @Test
    void shouldFailWhenFileNotFound() {
        UUID fileId = UUID.randomUUID();

        when(metadataRepository.findByIdForTenant(fileId, TENANT_ID))
                .thenReturn(Mono.error(new FileNotFoundException(fileId.toString())));

        StepVerifier.create(downloadFileUseCase.execute(fileId, TENANT_ID, USER_ID))
                .expectError(FileNotFoundException.class)
                .verify();
    }

    @Test
    void shouldFailWhenTenantAccessDenied() {
        UUID fileId = UUID.randomUUID();

        when(metadataRepository.findByIdForTenant(fileId, TENANT_ID))
                .thenReturn(Mono.error(new TenantAccessDeniedException(TENANT_ID, fileId.toString())));

        StepVerifier.create(downloadFileUseCase.execute(fileId, TENANT_ID, USER_ID))
                .expectError(TenantAccessDeniedException.class)
                .verify();
    }

    private FileMetadata createMetadata(UUID id, String tenantId, TransferStatus transferStatus, String pacsObjectKey) {
        FileMetadata metadata = new FileMetadata();
        metadata.setId(id);
        metadata.setTenantId(tenantId);
        metadata.setOriginalFilename("study.dcm");
        metadata.setContentType("application/dicom");
        metadata.setFileSize(1024L);
        metadata.setSha256Hash("abc123");
        metadata.setProcessingStatus(ProcessingStatus.TRANSFERRED);
        metadata.setTransferStatus(transferStatus);
        metadata.setPacsObjectKey(pacsObjectKey);
        metadata.setUploadedAt(Instant.now());
        return metadata;
    }
}
