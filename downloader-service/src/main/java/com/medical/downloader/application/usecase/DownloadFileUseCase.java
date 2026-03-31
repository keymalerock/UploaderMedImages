package com.medical.downloader.application.usecase;

import com.medical.common.domain.exception.FileNotFoundException;
import com.medical.common.domain.model.FileMetadata;
import com.medical.common.domain.model.TransferStatus;
import com.medical.downloader.domain.port.FileMetadataRepository;
import com.medical.downloader.domain.port.PacsTransferPort;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.UUID;

@Service
public class DownloadFileUseCase {

    private static final Logger log = LoggerFactory.getLogger(DownloadFileUseCase.class);

    private final FileMetadataRepository metadataRepository;
    private final PacsTransferPort pacsTransferPort;
    private final AuditUseCase auditUseCase;

    public DownloadFileUseCase(FileMetadataRepository metadataRepository,
                               PacsTransferPort pacsTransferPort,
                               AuditUseCase auditUseCase) {
        this.metadataRepository = metadataRepository;
        this.pacsTransferPort = pacsTransferPort;
        this.auditUseCase = auditUseCase;
    }

    public Mono<DownloadResult> execute(UUID fileId, String tenantId, String userId) {
        log.info("Download request from PACS: tenant={}, fileId={}, user={}", tenantId, fileId, userId);

        return metadataRepository.findByIdForTenant(fileId, tenantId)
                .flatMap(metadata -> {
                    if (metadata.getTransferStatus() != TransferStatus.COMPLETED
                            || metadata.getPacsObjectKey() == null) {
                        log.warn("File {} not yet available in PACS (transferStatus={}, pacsObjectKey={})",
                                fileId, metadata.getTransferStatus(), metadata.getPacsObjectKey());
                        return Mono.error(new FileNotFoundException(
                                "File is not yet available for download. Current status: "
                                        + metadata.getProcessingStatus()));
                    }

                    return auditUseCase.logDownload(fileId, tenantId, userId)
                            .onErrorResume(e -> {
                                log.warn("Audit log failed for download {}: {}", fileId, e.getMessage());
                                return Mono.empty();
                            })
                            .then(Mono.just(new DownloadResult(
                                    metadata,
                                    pacsTransferPort.fetchFile(metadata.getPacsObjectKey())
                            )));
                });
    }

    public record DownloadResult(FileMetadata metadata, Flux<byte[]> fileStream) {}
}
