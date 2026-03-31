package com.medical.downloader.adapter.in.web;

import com.medical.downloader.application.usecase.AuditUseCase;
import com.medical.common.domain.exception.PacsException;
import com.medical.common.domain.exception.PacsException.ErrorType;
import com.medical.common.domain.model.AuditLog;
import com.medical.common.domain.port.AuditLogRepository;
import com.medical.downloader.domain.port.PacsQueryPort;
import com.medical.downloader.domain.port.PacsQueryPort.DicomInstanceRef;
import com.medical.downloader.infrastructure.metrics.DownloadMetrics;
import com.medical.downloader.infrastructure.pacs.PacsProperties;
import com.medical.common.security.RequestIdentity;
import com.medical.common.security.RequestIdentityResolver;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class PacsQueryControllerTest {

    @Mock private PacsQueryPort pacsQueryPort;
    @Mock private AuditLogRepository auditLogRepository;
    @Mock private RequestIdentityResolver requestIdentityResolver;
    @Mock private DownloadMetrics downloadMetrics;

    private PacsQueryController controller;
    private ServerWebExchange exchange;

    private static final String VALID_STUDY_UID = "1.2.840.113619.2.55";
    private static final String TENANT_ID = "tenant-1";
    private static final String USER_ID = "user-1";

    @BeforeEach
    void setUp() {
        PacsProperties props = new PacsProperties();
        props.setMaxInstancesPerStudy(2000);
        props.setRetrievalConcurrency(2);
        props.setZipCompression(PacsProperties.ZipCompression.STORED);

        AuditUseCase auditUseCase = new AuditUseCase(auditLogRepository);
        controller = new PacsQueryController(pacsQueryPort, props, auditUseCase, requestIdentityResolver, downloadMetrics);
        exchange = MockServerWebExchange.from(
                MockServerHttpRequest.get("/api/v1/pacs/studies/" + VALID_STUDY_UID + "/download").build()
        );

        lenient().when(requestIdentityResolver.resolve(any(ServerWebExchange.class)))
                .thenReturn(Mono.just(new RequestIdentity(TENANT_ID, USER_ID)));
    }

    @Test
    @DisplayName("should stream study as ZIP with WADO-RS instances")
    void shouldStreamStudyAsZip() {
        DicomInstanceRef ref1 = new DicomInstanceRef(VALID_STUDY_UID, "1.2.3", "1.2.3.1");
        DicomInstanceRef ref2 = new DicomInstanceRef(VALID_STUDY_UID, "1.2.3", "1.2.3.2");

        when(pacsQueryPort.listStudyInstances(VALID_STUDY_UID))
                .thenReturn(Mono.just(List.of(ref1, ref2)));
        when(pacsQueryPort.retrieveInstance(any(), any(), any()))
                .thenReturn(Flux.just(new byte[]{0x00, 0x01, 0x02}));
        lenient().when(auditLogRepository.save(any())).thenAnswer(inv -> Mono.just(inv.getArgument(0, AuditLog.class)));

        StepVerifier.create(controller.downloadStudy(VALID_STUDY_UID, exchange))
                .assertNext(response -> {
                    assertThat(response.getStatusCode().value()).isEqualTo(200);
                    assertThat(response.getHeaders().getContentType().toString()).contains("application/zip");
                    assertThat(response.getBody()).isNotNull();

                    byte[] zipBytes = collectFlux(response.getBody());
                    assertThat(zipBytes.length).isGreaterThan(0);
                })
                .verifyComplete();
    }

    private static byte[] collectFlux(Flux<DataBuffer> flux) {
        DataBuffer joined = DataBufferUtils.join(flux).block();
        if (joined == null) return new byte[0];
        byte[] bytes = new byte[joined.readableByteCount()];
        joined.read(bytes);
        DataBufferUtils.release(joined);
        return bytes;
    }

    @Test
    @DisplayName("should reject null study UID")
    void shouldRejectNullStudyUid() {
        StepVerifier.create(controller.downloadStudy(null, exchange))
                .expectErrorMatches(e -> e instanceof PacsException
                        && ((PacsException) e).getErrorType() == ErrorType.INVALID_STUDY_UID)
                .verify();
    }

    @Test
    @DisplayName("should reject blank study UID")
    void shouldRejectBlankStudyUid() {
        StepVerifier.create(controller.downloadStudy("   ", exchange))
                .expectErrorMatches(e -> e instanceof PacsException
                        && ((PacsException) e).getErrorType() == ErrorType.INVALID_STUDY_UID)
                .verify();
    }

    @Test
    @DisplayName("should reject invalid DICOM UID format (letters)")
    void shouldRejectInvalidUidWithLetters() {
        StepVerifier.create(controller.downloadStudy("abc.123.456", exchange))
                .expectErrorMatches(e -> e instanceof PacsException
                        && ((PacsException) e).getErrorType() == ErrorType.INVALID_STUDY_UID)
                .verify();
    }

    @Test
    @DisplayName("should reject DICOM UID exceeding 64 characters")
    void shouldRejectOversizedUid() {
        String longUid = "1." + "2".repeat(63);
        StepVerifier.create(controller.downloadStudy(longUid, exchange))
                .expectErrorMatches(e -> e instanceof PacsException
                        && ((PacsException) e).getErrorType() == ErrorType.INVALID_STUDY_UID)
                .verify();
    }

    @Test
    @DisplayName("should fail when PACS returns no instances for study")
    void shouldFailWhenNoInstances() {
        when(pacsQueryPort.listStudyInstances(VALID_STUDY_UID))
                .thenReturn(Mono.just(List.of()));

        StepVerifier.create(controller.downloadStudy(VALID_STUDY_UID, exchange))
                .expectErrorMatches(e -> e instanceof PacsException
                        && ((PacsException) e).getErrorType() == ErrorType.STUDY_NOT_FOUND)
                .verify();
    }

    @Test
    @DisplayName("should fail when study exceeds max instances limit")
    void shouldFailWhenStudyTooLarge() {
        PacsProperties smallProps = new PacsProperties();
        smallProps.setMaxInstancesPerStudy(1);
        smallProps.setRetrievalConcurrency(2);
        AuditUseCase auditUseCase = new AuditUseCase(auditLogRepository);
        PacsQueryController smallController = new PacsQueryController(pacsQueryPort, smallProps, auditUseCase, requestIdentityResolver, downloadMetrics);

        DicomInstanceRef ref1 = new DicomInstanceRef(VALID_STUDY_UID, "1.2.3", "1.2.3.1");
        DicomInstanceRef ref2 = new DicomInstanceRef(VALID_STUDY_UID, "1.2.3", "1.2.3.2");

        when(pacsQueryPort.listStudyInstances(VALID_STUDY_UID))
                .thenReturn(Mono.just(List.of(ref1, ref2)));

        StepVerifier.create(smallController.downloadStudy(VALID_STUDY_UID, exchange))
                .expectErrorMatches(e -> e instanceof PacsException
                        && ((PacsException) e).getErrorType() == ErrorType.STUDY_TOO_LARGE)
                .verify();
    }

    @Test
    @DisplayName("should fail when PACS connectivity error occurs")
    void shouldFailOnPacsConnectivityError() {
        when(pacsQueryPort.listStudyInstances(VALID_STUDY_UID))
                .thenReturn(Mono.error(new PacsException(ErrorType.UNAVAILABLE, "PACS unreachable")));

        StepVerifier.create(controller.downloadStudy(VALID_STUDY_UID, exchange))
                .expectErrorMatches(e -> e instanceof PacsException
                        && ((PacsException) e).getErrorType() == ErrorType.UNAVAILABLE)
                .verify();
    }

    @Test
    @DisplayName("should fail when PACS times out")
    void shouldFailOnPacsTimeout() {
        when(pacsQueryPort.listStudyInstances(VALID_STUDY_UID))
                .thenReturn(Mono.error(new PacsException(ErrorType.TIMEOUT, "PACS timeout")));

        StepVerifier.create(controller.downloadStudy(VALID_STUDY_UID, exchange))
                .expectErrorMatches(e -> e instanceof PacsException
                        && ((PacsException) e).getErrorType() == ErrorType.TIMEOUT)
                .verify();
    }

    @Test
    @DisplayName("should continue download even if audit logging fails")
    void shouldContinueIfAuditFails() {
        DicomInstanceRef ref = new DicomInstanceRef(VALID_STUDY_UID, "1.2.3", "1.2.3.1");

        when(pacsQueryPort.listStudyInstances(VALID_STUDY_UID))
                .thenReturn(Mono.just(List.of(ref)));
        when(pacsQueryPort.retrieveInstance(any(), any(), any()))
                .thenReturn(Flux.just(new byte[]{0x00, 0x01}));
        when(auditLogRepository.save(any()))
                .thenReturn(Mono.error(new RuntimeException("Audit DB down")));

        StepVerifier.create(controller.downloadStudy(VALID_STUDY_UID, exchange))
                .assertNext(response -> {
                    assertThat(response.getStatusCode().value()).isEqualTo(200);
                    assertThat(response.getBody()).isNotNull();
                    byte[] zipBytes = collectFlux(response.getBody());
                    assertThat(zipBytes.length).isGreaterThan(0);
                })
                .verifyComplete();
    }

    @Test
    @DisplayName("should log audit to DB on successful PACS download")
    void shouldLogAuditOnSuccess() {
        DicomInstanceRef ref = new DicomInstanceRef(VALID_STUDY_UID, "1.2.3", "1.2.3.1");

        when(pacsQueryPort.listStudyInstances(VALID_STUDY_UID))
                .thenReturn(Mono.just(List.of(ref)));
        when(pacsQueryPort.retrieveInstance(any(), any(), any()))
                .thenReturn(Flux.just(new byte[]{0x00}));
        when(auditLogRepository.save(any())).thenAnswer(inv -> Mono.just(inv.getArgument(0, AuditLog.class)));

        StepVerifier.create(controller.downloadStudy(VALID_STUDY_UID, exchange))
                .assertNext(response -> {
                    assertThat(response.getStatusCode().value()).isEqualTo(200);
                    assertThat(collectFlux(response.getBody())).isNotEmpty();
                })
                .verifyComplete();

        verify(auditLogRepository).save(any());
    }

    @Test
    @DisplayName("should stream ZIP with multi-chunk PACS instance data")
    void shouldStreamZipWithMultiChunkData() {
        DicomInstanceRef ref = new DicomInstanceRef(VALID_STUDY_UID, "1.2.3", "1.2.3.1");
        byte[] chunk1 = new byte[]{0x00, 0x01, 0x02};
        byte[] chunk2 = new byte[]{0x03, 0x04, 0x05};
        byte[] chunk3 = new byte[]{0x06, 0x07};

        when(pacsQueryPort.listStudyInstances(VALID_STUDY_UID))
                .thenReturn(Mono.just(List.of(ref)));
        when(pacsQueryPort.retrieveInstance(VALID_STUDY_UID, "1.2.3", "1.2.3.1"))
                .thenReturn(Flux.just(chunk1, chunk2, chunk3));
        lenient().when(auditLogRepository.save(any())).thenAnswer(inv -> Mono.just(inv.getArgument(0, AuditLog.class)));

        StepVerifier.create(controller.downloadStudy(VALID_STUDY_UID, exchange))
                .assertNext(response -> {
                    assertThat(response.getStatusCode().value()).isEqualTo(200);
                    byte[] zipBytes = collectFlux(response.getBody());
                    assertThat(zipBytes.length).isGreaterThan(8);
                })
                .verifyComplete();
    }

    @Test
    @DisplayName("should stream ZIP using DEFLATED compression when configured")
    void shouldStreamZipWithDeflatedCompression() {
        PacsProperties deflatedProps = new PacsProperties();
        deflatedProps.setMaxInstancesPerStudy(2000);
        deflatedProps.setRetrievalConcurrency(2);
        deflatedProps.setZipCompression(PacsProperties.ZipCompression.DEFLATED);
        AuditUseCase auditUseCase = new AuditUseCase(auditLogRepository);
        PacsQueryController deflatedController = new PacsQueryController(pacsQueryPort, deflatedProps, auditUseCase, requestIdentityResolver, downloadMetrics);

        DicomInstanceRef ref = new DicomInstanceRef(VALID_STUDY_UID, "1.2.3", "1.2.3.1");

        when(pacsQueryPort.listStudyInstances(VALID_STUDY_UID))
                .thenReturn(Mono.just(List.of(ref)));
        when(pacsQueryPort.retrieveInstance(any(), any(), any()))
                .thenReturn(Flux.just(new byte[]{0x00, 0x01, 0x02, 0x03}));
        lenient().when(auditLogRepository.save(any())).thenAnswer(inv -> Mono.just(inv.getArgument(0, AuditLog.class)));

        StepVerifier.create(deflatedController.downloadStudy(VALID_STUDY_UID, exchange))
                .assertNext(response -> {
                    assertThat(response.getStatusCode().value()).isEqualTo(200);
                    byte[] zipBytes = collectFlux(response.getBody());
                    assertThat(zipBytes.length).isGreaterThan(0);
                })
                .verifyComplete();
    }

    @Test
    @DisplayName("should set proper Content-Disposition header with sanitized filename")
    void shouldSetContentDispositionHeader() {
        DicomInstanceRef ref = new DicomInstanceRef(VALID_STUDY_UID, "1.2.3", "1.2.3.1");

        when(pacsQueryPort.listStudyInstances(VALID_STUDY_UID))
                .thenReturn(Mono.just(List.of(ref)));
        lenient().when(pacsQueryPort.retrieveInstance(any(), any(), any()))
                .thenReturn(Flux.just(new byte[]{0x00}));
        lenient().when(auditLogRepository.save(any())).thenAnswer(inv -> Mono.just(inv.getArgument(0, AuditLog.class)));

        StepVerifier.create(controller.downloadStudy(VALID_STUDY_UID, exchange))
                .assertNext(response -> {
                    String disposition = response.getHeaders().getFirst("Content-Disposition");
                    assertThat(disposition).isNotNull();
                    assertThat(disposition).contains("attachment");
                    assertThat(disposition).contains(".zip");
                    assertThat(disposition).doesNotContain("/");
                })
                .verifyComplete();
    }

    @Test
    @DisplayName("should stream ZIP with multiple instances in same series")
    void shouldStreamZipWithMultipleInstances() {
        DicomInstanceRef ref1 = new DicomInstanceRef(VALID_STUDY_UID, "1.2.3", "1.2.3.1");
        DicomInstanceRef ref2 = new DicomInstanceRef(VALID_STUDY_UID, "1.2.3", "1.2.3.2");
        DicomInstanceRef ref3 = new DicomInstanceRef(VALID_STUDY_UID, "1.2.4", "1.2.4.1");

        when(pacsQueryPort.listStudyInstances(VALID_STUDY_UID))
                .thenReturn(Mono.just(List.of(ref1, ref2, ref3)));
        when(pacsQueryPort.retrieveInstance(any(), any(), any()))
                .thenReturn(Flux.just(new byte[]{0x44, 0x49, 0x43, 0x4D}));
        lenient().when(auditLogRepository.save(any())).thenAnswer(inv -> Mono.just(inv.getArgument(0, AuditLog.class)));

        StepVerifier.create(controller.downloadStudy(VALID_STUDY_UID, exchange))
                .assertNext(response -> {
                    assertThat(response.getStatusCode().value()).isEqualTo(200);
                    byte[] zipBytes = collectFlux(response.getBody());
                    assertThat(zipBytes.length).isGreaterThan(0);
                })
                .verifyComplete();

        verify(pacsQueryPort, times(3)).retrieveInstance(any(), any(), any());
    }
}
