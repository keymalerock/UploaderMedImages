package com.medical.uploader.domain.port;

import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.nio.file.Path;

public interface FileStoragePort {

    Mono<StorageResult> storeFile(Flux<byte[]> content, String filename, String tenantId);

    Flux<byte[]> readFile(Path filePath);

    Mono<Boolean> fileExists(Path filePath);

    Mono<Void> deleteFile(Path filePath);

    record StorageResult(String storedFilename, String localPath, long fileSize, String sha256Hash) {}
}
