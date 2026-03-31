package com.medical.downloader.application.usecase;

import com.medical.common.domain.model.AuditLog;
import com.medical.common.domain.port.AuditLogRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AuditUseCaseTest {

    @Mock
    private AuditLogRepository auditLogRepository;

    private AuditUseCase auditUseCase;

    @BeforeEach
    void setUp() {
        auditUseCase = new AuditUseCase(auditLogRepository);
    }

    @Test
    void shouldLogDownloadAction() {
        UUID fileId = UUID.randomUUID();
        String tenantId = "tenant-1";
        String userId = "user-1";

        when(auditLogRepository.save(any())).thenAnswer(invocation -> Mono.just(invocation.getArgument(0)));

        StepVerifier.create(auditUseCase.logDownload(fileId, tenantId, userId))
                .verifyComplete();

        ArgumentCaptor<AuditLog> captor = ArgumentCaptor.forClass(AuditLog.class);
        verify(auditLogRepository).save(captor.capture());

        AuditLog saved = captor.getValue();
        assertThat(saved.getFileId()).isEqualTo(fileId);
        assertThat(saved.getTenantId()).isEqualTo(tenantId);
        assertThat(saved.getAction()).isEqualTo("DOWNLOAD");
        assertThat(saved.getPerformedBy()).isEqualTo(userId);
    }

    @Test
    void shouldReturnAuditTrail() {
        UUID fileId = UUID.randomUUID();

        AuditLog log1 = AuditLog.of(fileId, "t1", "UPLOAD", "File uploaded", "user1");
        AuditLog log2 = AuditLog.of(fileId, "t1", "DOWNLOAD", "File downloaded", "user2");

        when(auditLogRepository.findByFileIdOrderByCreatedAtAsc(fileId))
                .thenReturn(Flux.just(log1, log2));

        StepVerifier.create(auditUseCase.getAuditTrail(fileId))
                .expectNext(log1)
                .expectNext(log2)
                .verifyComplete();
    }
}
