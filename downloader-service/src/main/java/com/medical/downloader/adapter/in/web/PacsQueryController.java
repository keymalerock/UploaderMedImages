package com.medical.downloader.adapter.in.web;

import static com.medical.common.util.LogSanitizer.sanitizeForLog;

import com.medical.downloader.application.usecase.AuditUseCase;
import com.medical.common.domain.exception.PacsException;
import com.medical.common.domain.exception.PacsException.ErrorType;
import com.medical.downloader.domain.port.PacsQueryPort;
import com.medical.downloader.domain.port.PacsQueryPort.DicomInstanceRef;
import com.medical.common.security.RequestIdentity;
import com.medical.common.security.RequestIdentityResolver;
import com.medical.downloader.infrastructure.metrics.DownloadMetrics;
import com.medical.downloader.infrastructure.pacs.PacsProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.core.io.buffer.DefaultDataBufferFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.io.IOException;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

@RestController
@RequestMapping("/api/v1/pacs")
public class PacsQueryController {

    private static final Logger log = LoggerFactory.getLogger(PacsQueryController.class);

    /** DICOM UID pattern: digits and dots, max 64 characters */
    private static final Pattern DICOM_UID_PATTERN = Pattern.compile("^[0-9][0-9.]{0,63}$");

    /** ZIP pipe buffer size between writer and reader */
    private static final int PIPE_BUFFER_SIZE = 262_144;
    /** DataBuffer chunk size for client streaming */
    private static final int READ_CHUNK_SIZE = 16_384;
    /** ZIP stream timeout duration */
    private static final Duration ZIP_STREAM_TIMEOUT = Duration.ofMinutes(30);
    private static final DefaultDataBufferFactory BUFFER_FACTORY = new DefaultDataBufferFactory();

    private record RetrievedInstance(DicomInstanceRef ref, Flux<byte[]> dataStream) {}

    private final PacsQueryPort pacsQueryPort;
    private final PacsProperties pacsProperties;
    private final AuditUseCase auditUseCase;
    private final RequestIdentityResolver requestIdentityResolver;
    private final DownloadMetrics downloadMetrics;
    private final Semaphore zipConcurrencyLimit;
    private final AtomicLong globalMemoryUsage = new AtomicLong(0);
    private final long maxMemoryBudgetBytes;

    public PacsQueryController(PacsQueryPort pacsQueryPort, PacsProperties pacsProperties,
                               AuditUseCase auditUseCase,
                               RequestIdentityResolver requestIdentityResolver,
                               DownloadMetrics downloadMetrics) {
        this.pacsQueryPort = pacsQueryPort;
        this.pacsProperties = pacsProperties;
        this.auditUseCase = auditUseCase;
        this.requestIdentityResolver = requestIdentityResolver;
        this.downloadMetrics = downloadMetrics;
        this.zipConcurrencyLimit = new Semaphore(pacsProperties.getMaxConcurrentDownloads(), true);
        this.maxMemoryBudgetBytes = pacsProperties.getMaxMemoryBudgetBytes();
        log.info("PACS ZIP downloads: maxConcurrent={}, retrievalConcurrency={}, memoryBudget={}MB",
                pacsProperties.getMaxConcurrentDownloads(),
                pacsProperties.getRetrievalConcurrency(),
                maxMemoryBudgetBytes / (1024 * 1024));
    }

    @GetMapping("/studies/{studyUid}/download")
    public Mono<ResponseEntity<Flux<DataBuffer>>> downloadStudy(
            @PathVariable String studyUid,
            ServerWebExchange exchange) {
        return requestIdentityResolver.resolve(exchange)
                .flatMap(identity -> validateStudyUid(studyUid)
                        .then(Mono.defer(() -> downloadStudyArchive(studyUid, identity))));
    }

    private Mono<ResponseEntity<Flux<DataBuffer>>> downloadStudyArchive(String studyUid, RequestIdentity identity) {
        log.info("PACS download request: study={}", sanitizeForLog(studyUid));

        return pacsQueryPort.listStudyInstances(studyUid)
                .flatMap(instances -> {
                    if (instances.isEmpty()) {
                        return Mono.<ResponseEntity<Flux<DataBuffer>>>error(
                                new PacsException(ErrorType.STUDY_NOT_FOUND,
                                        "No instances found for study: " + studyUid));
                    }

                    int maxInstances = pacsProperties.getMaxInstancesPerStudy();
                    if (instances.size() > maxInstances) {
                        return Mono.<ResponseEntity<Flux<DataBuffer>>>error(
                                new PacsException(ErrorType.STUDY_TOO_LARGE,
                                        "Study has " + instances.size()
                                                + " instances (max allowed: " + maxInstances + ")"));
                    }

                    log.info("Streaming ZIP for study {} with {} instances",
                            sanitizeForLog(studyUid), instances.size());

                    return auditUseCase.logPacsDownload(identity.tenantId(), studyUid, identity.userId())
                            .onErrorResume(e -> {
                                log.warn("Audit log failed for PACS download study={}: {}",
                                        sanitizeForLog(studyUid), e.getMessage());
                                return Mono.empty();
                            })
                            .then(Mono.fromSupplier(() -> {
                                Flux<DataBuffer> zipStream = streamZip(instances, studyUid);
                                String safeFilename = studyUid.replaceAll("[^0-9.]", "_");

                                return ResponseEntity.ok()
                                        .contentType(MediaType.parseMediaType("application/zip"))
                                        .header(HttpHeaders.CONTENT_DISPOSITION,
                                                "attachment; filename=\"" + safeFilename + ".zip\"")
                                        .body(zipStream);
                            }));
                });
    }

    private Mono<Void> validateStudyUid(String studyUid) {
        if (studyUid == null || studyUid.isBlank()) {
            return Mono.error(new PacsException(ErrorType.INVALID_STUDY_UID, "Study Instance UID is required"));
        }
        if (!DICOM_UID_PATTERN.matcher(studyUid).matches()) {
            return Mono.error(new PacsException(ErrorType.INVALID_STUDY_UID,
                    "Invalid DICOM UID format. Must be digits and dots, max 64 characters"));
        }
        return Mono.empty();
    }

    /**
     * Streams ZIP archive using pipe-based architecture for O(1) memory usage.
     * Virtual thread writes to PipedOutputStream while reactive layer reads from PipedInputStream.
     */
    private Flux<DataBuffer> streamZip(List<DicomInstanceRef> instances, String studyUid) {
        boolean useStored = pacsProperties.getZipCompression() == PacsProperties.ZipCompression.STORED;

        return Flux.<DataBuffer, PipedInputStream>using(
                () -> createZipPipe(instances, studyUid, useStored),
                pis -> DataBufferUtils.readInputStream(() -> pis, BUFFER_FACTORY, READ_CHUNK_SIZE),
                pis -> {
                    try { pis.close(); } catch (IOException ignored) {}
                }
        ).timeout(Duration.ofMinutes(45))
         .doOnDiscard(DataBuffer.class, DataBufferUtils::release);
    }

    private PipedInputStream createZipPipe(List<DicomInstanceRef> instances, String studyUid,
                                           boolean useStored) throws IOException {
        PipedOutputStream pos = new PipedOutputStream();
        PipedInputStream pis = new PipedInputStream(pos, PIPE_BUFFER_SIZE);
        int retrievalConcurrency = Math.max(1, pacsProperties.getRetrievalConcurrency());

        Thread.ofVirtual().name("zip-" + sanitizeForLog(studyUid)).start(() -> {
            Instant zipStart = Instant.now();
            downloadMetrics.pacsDownloadStarted();
            try {
                if (!zipConcurrencyLimit.tryAcquire(30, java.util.concurrent.TimeUnit.SECONDS)) {
                    log.warn("ZIP concurrency limit reached for study {}", sanitizeForLog(studyUid));
                    pos.close();
                    return;
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                try { pos.close(); } catch (IOException ignored) {}
                return;
            } catch (IOException e) {
                return;
            }
            try (ZipOutputStream zos = new ZipOutputStream(pos)) {
                if (!useStored) {
                    zos.setLevel(java.util.zip.Deflater.BEST_SPEED);
                    log.debug("ZIP using DEFLATED compression level {}", java.util.zip.Deflater.BEST_SPEED);
                } else {
                    log.debug("ZIP using STORED (no compression)");
                }

                Flux<RetrievedInstance> retrievalFlux = Flux.fromIterable(instances)
                        .flatMap(ref -> Mono.just(new RetrievedInstance(
                                        ref,
                                        pacsQueryPort.retrieveInstance(
                                                ref.studyUid(), ref.seriesUid(), ref.instanceUid())
                                                .timeout(ZIP_STREAM_TIMEOUT)
                                                .switchIfEmpty(Flux.error(new PacsException(ErrorType.PROTOCOL_ERROR,
                                                        "PACS returned empty data for instance: " + ref.instanceUid())))
                                )), retrievalConcurrency, retrievalConcurrency * 2);

                AtomicInteger writtenCount = new AtomicInteger(0);
                AtomicInteger processedCount = new AtomicInteger(0);
                retrievalFlux = retrievalFlux
                        .doOnNext(retrieved -> {
                            int c = processedCount.incrementAndGet();
                            log.debug("ZIP processing instance {}: {}", c, sanitizeForLog(retrieved.ref().instanceUid()));
                        })
                        .doOnError(e -> log.error("ZIP retrieval flux error: {}", e.getMessage(), e))
                        .doOnComplete(() -> log.debug("ZIP retrieval flux completed with {} instances", processedCount.get()));

                for (RetrievedInstance retrieved : retrievalFlux.toIterable()) {
                    writeZipEntry(zos, retrieved.ref(), retrieved.dataStream(), useStored, writtenCount);
                    writtenCount.incrementAndGet();
                }

                int written = writtenCount.get();
                int processed = processedCount.get();
                int expected = instances.size();
                log.info("ZIP final stats for study {}: processed={}, written={}, expected={}",
                        sanitizeForLog(studyUid), processed, written, expected);
                if (written != expected) {
                    log.error("ZIP incomplete for study {}: wrote {}/{} instances (processed: {})",
                            sanitizeForLog(studyUid), written, expected, processed);
                } else {
                    log.info("ZIP streaming complete for study {}: {}/{} instances",
                            sanitizeForLog(studyUid), written, expected);
                }
                downloadMetrics.pacsDownloadCompleted(Duration.between(zipStart, Instant.now()), written);
            } catch (IOException e) {
                downloadMetrics.pacsDownloadFailed();
                if (e.getMessage() != null && e.getMessage().contains("Pipe closed")) {
                    log.debug("ZIP pipe closed (client disconnected): {}", e.getMessage());
                } else {
                    log.error("ZIP I/O error for study {}: {}", sanitizeForLog(studyUid), e.getMessage(), e);
                }
            } catch (Exception e) {
                downloadMetrics.pacsDownloadFailed();
                log.error("ZIP stream error for study {}: {}",
                        sanitizeForLog(studyUid), e.getMessage(), e);
            } finally {
                zipConcurrencyLimit.release();
                try { pos.close(); } catch (IOException ignored) {}
            }
        });

        return pis;
    }

    private void writeZipEntry(ZipOutputStream zos, DicomInstanceRef ref, Flux<byte[]> dataStream,
                               boolean useStored, AtomicInteger writtenCount) throws IOException {
        String entryName = ref.studyUid() + "/" + ref.seriesUid() + "/" + ref.instanceUid() + ".dcm";
        ZipEntry entry = new ZipEntry(entryName);

        if (useStored) {
            // Must buffer to get size and CRC for STORED method
            List<byte[]> chunks = dataStream.collectList().block(ZIP_STREAM_TIMEOUT);
            if (chunks == null || chunks.isEmpty()) {
                throw new IOException("Empty data from PACS for instance: " + ref.instanceUid());
            }

            int totalSize = chunks.stream().mapToInt(b -> b.length).sum();
            long currentUsage = globalMemoryUsage.addAndGet(totalSize);
            try {
                if (currentUsage > maxMemoryBudgetBytes) {
                    log.warn("Global ZIP memory budget exceeded for STORED entry: {}MB / {}MB",
                            currentUsage / (1024 * 1024), maxMemoryBudgetBytes / (1024 * 1024));
                    throw new IOException("Download memory budget exceeded for STORED entries");
                }

                entry.setMethod(ZipEntry.STORED);
                entry.setSize(totalSize);
                entry.setCompressedSize(totalSize);
                CRC32 crc = new CRC32();
                for (byte[] chunk : chunks) {
                    crc.update(chunk);
                }
                entry.setCrc(crc.getValue());

                zos.putNextEntry(entry);
                for (byte[] chunk : chunks) {
                    zos.write(chunk);
                }
            } finally {
                globalMemoryUsage.addAndGet(-totalSize);
            }
        } else {
            entry.setMethod(ZipEntry.DEFLATED);
            zos.putNextEntry(entry);
            for (byte[] chunk : dataStream.toIterable()) {
                zos.write(chunk);
            }
        }
        zos.closeEntry();
        zos.flush();

        if (writtenCount.get() < 5 || writtenCount.get() % 100 == 0) {
            log.info("ZIP entry {}: size={} bytes, method={}", entryName,
                    entry.getSize(),
                    entry.getMethod() == ZipEntry.STORED ? "STORED" : "DEFLATED");
        }
    }

}
