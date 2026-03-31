package com.medical.downloader.application.usecase;

import com.medical.common.domain.exception.FileNotFoundException;
import com.medical.common.domain.model.FileMetadata;
import com.medical.common.domain.model.ProcessingStatus;
import com.medical.common.domain.model.TransferStatus;
import com.medical.common.domain.port.AuditLogRepository;
import com.medical.downloader.domain.port.FileMetadataRepository;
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
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class FileStatusUseCaseTest {

    @Mock
    private FileMetadataRepository metadataRepository;

    @Mock
    private AuditLogRepository auditLogRepository;

    private FileStatusUseCase fileStatusUseCase;

    private static final String TENANT_ID = "tenant-1";

    @BeforeEach
    void setUp() {
        AuditUseCase auditUseCase = new AuditUseCase(auditLogRepository);
        fileStatusUseCase = new FileStatusUseCase(metadataRepository, auditUseCase);
    }

    @Test
    void shouldReturnFileStatus() {
        UUID fileId = UUID.randomUUID();
        FileMetadata metadata = createMetadata(fileId, TENANT_ID);

        when(metadataRepository.findByIdForTenant(fileId, TENANT_ID)).thenReturn(Mono.just(metadata));

        StepVerifier.create(fileStatusUseCase.getFileStatus(fileId, TENANT_ID))
                .assertNext(result -> {
                    assertThat(result.getId()).isEqualTo(fileId);
                    assertThat(result.getTenantId()).isEqualTo(TENANT_ID);
                    assertThat(result.getProcessingStatus()).isEqualTo(ProcessingStatus.TRANSFERRED);
                })
                .verifyComplete();
    }

    @Test
    void shouldReturnErrorWhenFileNotFound() {
        UUID fileId = UUID.randomUUID();

        when(metadataRepository.findByIdForTenant(fileId, TENANT_ID))
                .thenReturn(Mono.error(new FileNotFoundException(fileId.toString())));

        StepVerifier.create(fileStatusUseCase.getFileStatus(fileId, TENANT_ID))
                .expectError(FileNotFoundException.class)
                .verify();
    }

    @Test
    void shouldListFilesForTenant() {
        FileMetadata m1 = createMetadata(UUID.randomUUID(), TENANT_ID);
        FileMetadata m2 = createMetadata(UUID.randomUUID(), TENANT_ID);

        when(metadataRepository.findByTenantId(TENANT_ID, 20, 0)).thenReturn(Flux.just(m1, m2));

        StepVerifier.create(fileStatusUseCase.listFiles(TENANT_ID, 20, 0))
                .expectNext(m1)
                .expectNext(m2)
                .verifyComplete();
    }

    private FileMetadata createMetadata(UUID id, String tenantId) {
        FileMetadata metadata = new FileMetadata();
        metadata.setId(id);
        metadata.setTenantId(tenantId);
        metadata.setOriginalFilename("test.dcm");
        metadata.setContentType("application/dicom");
        metadata.setFileSize(2048L);
        metadata.setProcessingStatus(ProcessingStatus.TRANSFERRED);
        metadata.setTransferStatus(TransferStatus.COMPLETED);
        metadata.setUploadedAt(Instant.now());
        return metadata;
    }
}
