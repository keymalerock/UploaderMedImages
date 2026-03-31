package com.medical.uploader.infrastructure.pacs;

import com.medical.common.domain.exception.PacsException;
import com.medical.uploader.domain.port.PacsTransferPort;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.reactor.circuitbreaker.operator.CircuitBreakerOperator;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.dcm4che3.data.Attributes;
import org.dcm4che3.data.Tag;
import org.dcm4che3.data.UID;
import org.dcm4che3.data.VR;
import org.dcm4che3.io.DicomInputStream;
import org.dcm4che3.net.ApplicationEntity;
import org.dcm4che3.net.Association;
import org.dcm4che3.net.Connection;
import org.dcm4che3.net.Device;
import org.dcm4che3.net.DimseRSPHandler;
import org.dcm4che3.net.InputStreamDataWriter;
import org.dcm4che3.net.pdu.AAssociateRQ;
import org.dcm4che3.net.pdu.PresentationContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

public class DimsePacsTransferAdapter implements PacsTransferPort {

    private static final Logger log = LoggerFactory.getLogger(DimsePacsTransferAdapter.class);

    private final CircuitBreaker circuitBreaker;
    private final Device device;
    private final ApplicationEntity ae;
    private final Connection localConn;
    private final ExecutorService executor;

    @Value("${pacs.dimse.called-ae-title:MAIN}")
    private String calledAeTitle;

    @Value("${pacs.dimse.host:localhost}")
    private String remoteHost;

    @Value("${pacs.dimse.port:11112}")
    private int remotePort;

    @Value("${pacs.dimse.timeout-ms:60000}")
    private int timeoutMs;

    @Value("${pacs.dimse.max-pdu-length:16352}")
    private int maxPduLength;

    @Value("${pacs.dimse.association-idle-timeout-ms:30000}")
    private int associationIdleTimeoutMs;

    @Value("${pacs.transfer.max-retries:2}")
    private int maxRetries;

    public DimsePacsTransferAdapter(
            @Value("${pacs.dimse.calling-ae-title:UPLOADER}") String callingAeTitle) {

        this.device = new Device(callingAeTitle);
        this.localConn = new Connection();
        this.ae = new ApplicationEntity(callingAeTitle);
        this.ae.setAssociationInitiator(true);
        this.ae.addConnection(localConn);

        device.addConnection(localConn);
        device.addApplicationEntity(ae);

        this.executor = Executors.newVirtualThreadPerTaskExecutor();
        device.setExecutor(executor);
        device.setScheduledExecutor(Executors.newSingleThreadScheduledExecutor(
                Thread.ofVirtual().name("dimse-scheduler-").factory()));

        this.circuitBreaker = CircuitBreaker.of("pacs-dimse-transfer",
                CircuitBreakerConfig.custom()
                        .slidingWindowType(CircuitBreakerConfig.SlidingWindowType.COUNT_BASED)
                        .slidingWindowSize(10)
                        .failureRateThreshold(50)
                        .waitDurationInOpenState(Duration.ofSeconds(30))
                        .permittedNumberOfCallsInHalfOpenState(3)
                        .recordExceptions(PacsException.class, CompletionException.class, IOException.class)
                        .build());
    }

    @PostConstruct
    void init() {
        log.info("PACS DIMSE adapter initialized: callingAE={}, calledAE={}, remote={}:{}, " +
                        "maxPDU={}, timeout={}ms, assocIdle={}ms",
                ae.getAETitle(), calledAeTitle, remoteHost, remotePort,
                maxPduLength, timeoutMs, associationIdleTimeoutMs);
        circuitBreaker.getEventPublisher()
                .onStateTransition(event -> log.warn("PACS DIMSE circuit breaker state: {}",
                        event.getStateTransition()));
    }

    @PreDestroy
    void shutdown() {
        executor.shutdown();
        try {
            if (!executor.awaitTermination(10, TimeUnit.SECONDS)) {
                executor.shutdownNow();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            executor.shutdownNow();
        }
        log.info("PACS DIMSE adapter shutdown complete");
    }

    @Override
    public Mono<TransferResult> transferWithRetry(Path filePath, String objectKey, String contentType) {
        return Mono.defer(() -> attemptTransfer(filePath, objectKey, 1))
                .transformDeferred(CircuitBreakerOperator.of(circuitBreaker))
                .onErrorResume(CallNotPermittedException.class, e -> {
                    log.warn("PACS DIMSE circuit breaker is OPEN — fast-failing transfer for {}", objectKey);
                    return Mono.just(new TransferResult(false, null, 0,
                            "PACS DIMSE circuit breaker open — service temporarily unavailable"));
                });
    }

    private Mono<TransferResult> attemptTransfer(Path filePath, String objectKey, int attempt) {
        return cstore(filePath, objectKey)
                .map(key -> new TransferResult(true, key, attempt, null))
                .onErrorResume(e -> {
                    log.warn("PACS DIMSE transfer attempt {} failed for {}: {}",
                            attempt, objectKey, e.getMessage());

                    if (attempt <= maxRetries) {
                        Duration backoff = Duration.ofSeconds((long) Math.pow(2, attempt));
                        log.info("Retrying PACS DIMSE transfer for {} (attempt {}) after {}s backoff",
                                objectKey, attempt + 1, backoff.toSeconds());
                        return Mono.delay(backoff)
                                .then(attemptTransfer(filePath, objectKey, attempt + 1));
                    }

                    log.error("PACS DIMSE transfer exhausted all retries for {}", objectKey);
                    return Mono.just(new TransferResult(false, null, attempt, e.getMessage()));
                });
    }

    private Mono<String> cstore(Path filePath, String objectKey) {
        return Mono.<String>fromCallable(() -> performCStore(filePath, objectKey))
                .subscribeOn(Schedulers.boundedElastic());
    }

    private String performCStore(Path filePath, String objectKey) throws Exception {
        if (!Files.exists(filePath)) {
            throw new PacsException(PacsException.ErrorType.PROTOCOL_ERROR,
                    "File not found for DIMSE C-STORE: " + filePath);
        }

        // Read DICOM metadata to get SOP Class UID and Transfer Syntax
        String sopClassUid;
        String sopInstanceUid;
        String transferSyntaxUid;
        try (DicomInputStream dis = new DicomInputStream(
                new BufferedInputStream(Files.newInputStream(filePath)))) {
            dis.setIncludeBulkData(DicomInputStream.IncludeBulkData.NO);
            Attributes fmi = dis.readFileMetaInformation();
            Attributes dataset = dis.readDataset();

            if (fmi != null) {
                sopClassUid = fmi.getString(Tag.MediaStorageSOPClassUID);
                sopInstanceUid = fmi.getString(Tag.MediaStorageSOPInstanceUID);
                transferSyntaxUid = fmi.getString(Tag.TransferSyntaxUID, UID.ImplicitVRLittleEndian);
            } else {
                sopClassUid = dataset.getString(Tag.SOPClassUID);
                sopInstanceUid = dataset.getString(Tag.SOPInstanceUID);
                transferSyntaxUid = UID.ImplicitVRLittleEndian;
            }

            if (sopClassUid == null || sopInstanceUid == null) {
                throw new PacsException(PacsException.ErrorType.PROTOCOL_ERROR,
                        "DICOM file missing SOP Class/Instance UID: " + filePath);
            }
        }

        log.info("DIMSE C-STORE: file={}, sopClass={}, sopInstance={}, transferSyntax={}, remote={}:{}",
                filePath.getFileName(), sopClassUid, sopInstanceUid, transferSyntaxUid,
                remoteHost, remotePort);

        // Build association request
        Connection remoteConn = new Connection();
        remoteConn.setHostname(remoteHost);
        remoteConn.setPort(remotePort);

        AAssociateRQ rq = new AAssociateRQ();
        rq.setCalledAET(calledAeTitle);
        rq.setCallingAET(ae.getAETitle());
        rq.addPresentationContext(new PresentationContext(
                1, sopClassUid, transferSyntaxUid));
        // Also offer Explicit VR Little Endian as fallback
        if (!UID.ExplicitVRLittleEndian.equals(transferSyntaxUid)) {
            rq.addPresentationContext(new PresentationContext(
                    3, sopClassUid, UID.ExplicitVRLittleEndian));
        }
        rq.setMaxPDULength(maxPduLength);

        Association association = null;
        try {
            association = ae.connect(remoteConn, rq);
            log.debug("DIMSE association established with {}:{}", remoteHost, remotePort);

            // Perform C-STORE
            try (DicomInputStream dis = new DicomInputStream(
                    new BufferedInputStream(Files.newInputStream(filePath)))) {
                dis.setIncludeBulkData(DicomInputStream.IncludeBulkData.YES);
                dis.readFileMetaInformation();

                InputStreamDataWriter dataWriter = new InputStreamDataWriter(dis);

                final int[] responseStatus = new int[]{-1};
                DimseRSPHandler rspHandler = new DimseRSPHandler(association.nextMessageID()) {
                    @Override
                    public void onDimseRSP(Association as, Attributes cmd, Attributes data) {
                        super.onDimseRSP(as, cmd, data);
                        responseStatus[0] = cmd.getInt(Tag.Status, -1);
                    }
                };

                association.cstore(sopClassUid, sopInstanceUid, 0,
                        dataWriter, transferSyntaxUid, rspHandler);

                association.waitForOutstandingRSP();

                if (responseStatus[0] != 0x0000 && responseStatus[0] != 0xFF00) {
                    String statusHex = String.format("0x%04X", responseStatus[0]);
                    if (responseStatus[0] == 0xA700 || responseStatus[0] == 0xA900) {
                        throw new PacsException(PacsException.ErrorType.UNAVAILABLE,
                                "PACS refused C-STORE (status " + statusHex + "): out of resources");
                    }
                    if ((responseStatus[0] & 0xF000) == 0xC000) {
                        throw new PacsException(PacsException.ErrorType.PROTOCOL_ERROR,
                                "PACS C-STORE failed (status " + statusHex + "): unable to process");
                    }
                    throw new PacsException(PacsException.ErrorType.PROTOCOL_ERROR,
                            "PACS C-STORE returned unexpected status: " + statusHex);
                }
            }

            log.info("DIMSE C-STORE successful for {} (SOP Instance: {})", objectKey, sopInstanceUid);
            return objectKey;

        } catch (PacsException e) {
            throw e;
        } catch (Exception e) {
            throw mapDimseException(e, objectKey);
        } finally {
            if (association != null) {
                try {
                    association.release();
                    log.debug("DIMSE association released");
                } catch (Exception e) {
                    log.warn("Error releasing DIMSE association: {}", e.getMessage());
                    try { association.abort(); } catch (Exception ignored) {}
                }
            }
        }
    }

    private PacsException mapDimseException(Throwable ex, String objectKey) {
        String message = ex.getMessage() != null ? ex.getMessage().toLowerCase() : "";

        if (message.contains("timeout") || message.contains("timed out")) {
            return new PacsException(PacsException.ErrorType.TIMEOUT,
                    "PACS DIMSE timeout for: " + objectKey, ex);
        }

        if (message.contains("connection") || message.contains("refused") ||
                message.contains("unreachable") || message.contains("reset")) {
            return new PacsException(PacsException.ErrorType.UNAVAILABLE,
                    "PACS DIMSE connection error for: " + objectKey, ex);
        }

        if (message.contains("rejected") || message.contains("a-associate")) {
            return new PacsException(PacsException.ErrorType.UNAVAILABLE,
                    "PACS DIMSE association rejected for: " + objectKey, ex);
        }

        if (ex instanceof IOException) {
            return new PacsException(PacsException.ErrorType.UNAVAILABLE,
                    "PACS DIMSE I/O error for: " + objectKey, ex);
        }

        return new PacsException(PacsException.ErrorType.PROTOCOL_ERROR,
                "Unexpected DIMSE error for: " + objectKey, ex);
    }
}
