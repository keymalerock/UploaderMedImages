package com.medical.uploader.application.usecase;

import com.medical.common.domain.model.AuditLog;
import com.medical.common.domain.port.AuditLogRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AuditUseCaseTest {

    @Mock private AuditLogRepository repository;

    private AuditUseCase auditUseCase;

    private final UUID fileId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        auditUseCase = new AuditUseCase(repository);
    }

    @Test
    @DisplayName("should save upload log with correct data")
    void shouldSaveUploadLog() {
        when(repository.save(any(AuditLog.class))).thenAnswer(inv -> Mono.just(inv.getArgument(0)));

        ArgumentCaptor<AuditLog> captor = ArgumentCaptor.forClass(AuditLog.class);

        StepVerifier.create(auditUseCase.logUpload(fileId, "tenant-1", "scan.dcm", "user-1"))
                .verifyComplete();

        verify(repository).save(captor.capture());
        AuditLog saved = captor.getValue();
        assertThat(saved.getFileId()).isEqualTo(fileId);
        assertThat(saved.getTenantId()).isEqualTo("tenant-1");
        assertThat(saved.getAction()).isEqualTo("UPLOAD");
        assertThat(saved.getDetails()).contains("scan.dcm");
        assertThat(saved.getPerformedBy()).isEqualTo("user-1");
    }

    @Test
    @DisplayName("should save scan result")
    void shouldSaveScanResult() {
        when(repository.save(any(AuditLog.class))).thenAnswer(inv -> Mono.just(inv.getArgument(0)));

        StepVerifier.create(auditUseCase.logScanResult(fileId, "tenant-1", "CLEAN"))
                .verifyComplete();

        ArgumentCaptor<AuditLog> captor = ArgumentCaptor.forClass(AuditLog.class);
        verify(repository).save(captor.capture());
        assertThat(captor.getValue().getAction()).isEqualTo("VIRUS_SCAN");
        assertThat(captor.getValue().getDetails()).contains("CLEAN");
    }

    @Test
    @DisplayName("should save successful transfer")
    void shouldSaveTransferSuccess() {
        when(repository.save(any(AuditLog.class))).thenAnswer(inv -> Mono.just(inv.getArgument(0)));

        StepVerifier.create(auditUseCase.logTransferSuccess(fileId, "tenant-1", "tenant-1/scan.dcm"))
                .verifyComplete();

        ArgumentCaptor<AuditLog> captor = ArgumentCaptor.forClass(AuditLog.class);
        verify(repository).save(captor.capture());
        assertThat(captor.getValue().getAction()).isEqualTo("PACS_TRANSFER");
        assertThat(captor.getValue().getDetails()).contains("tenant-1/scan.dcm");
    }

    @Test
    @DisplayName("should save transfer failure with attempt count")
    void shouldSaveTransferFailure() {
        when(repository.save(any(AuditLog.class))).thenAnswer(inv -> Mono.just(inv.getArgument(0)));

        StepVerifier.create(auditUseCase.logTransferFailure(fileId, "tenant-1", "Connection refused", 3))
                .verifyComplete();

        ArgumentCaptor<AuditLog> captor = ArgumentCaptor.forClass(AuditLog.class);
        verify(repository).save(captor.capture());
        assertThat(captor.getValue().getAction()).isEqualTo("PACS_TRANSFER_FAILED");
        assertThat(captor.getValue().getDetails()).contains("3 retries");
        assertThat(captor.getValue().getDetails()).contains("Connection refused");
    }

    @Test
    @DisplayName("should return ordered audit trail")
    void shouldReturnAuditTrail() {
        AuditLog log1 = AuditLog.of(fileId, "tenant-1", "UPLOAD", "uploaded", "user-1");
        AuditLog log2 = AuditLog.of(fileId, "tenant-1", "VIRUS_SCAN", "CLEAN", "SYSTEM");

        when(repository.findByFileIdOrderByCreatedAtAsc(fileId)).thenReturn(Flux.just(log1, log2));

        StepVerifier.create(auditUseCase.getAuditTrail(fileId))
                .assertNext(l -> assertThat(l.getAction()).isEqualTo("UPLOAD"))
                .assertNext(l -> assertThat(l.getAction()).isEqualTo("VIRUS_SCAN"))
                .verifyComplete();
    }
}
