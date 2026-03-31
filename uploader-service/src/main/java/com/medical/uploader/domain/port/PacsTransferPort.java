package com.medical.uploader.domain.port;

import reactor.core.publisher.Mono;

import java.nio.file.Path;

public interface PacsTransferPort {

    Mono<TransferResult> transferWithRetry(Path filePath, String objectKey, String contentType);

    record TransferResult(boolean success, String objectKey, int attempts, String errorMessage) {}
}
