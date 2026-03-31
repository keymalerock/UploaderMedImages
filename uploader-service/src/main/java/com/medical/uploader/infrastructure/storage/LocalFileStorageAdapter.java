package com.medical.uploader.infrastructure.storage;

import com.medical.common.domain.exception.FileValidationException;
import com.medical.common.domain.exception.StorageCapacityExceededException;
import com.medical.uploader.domain.port.FileStoragePort;
import com.medical.uploader.infrastructure.config.StorageConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.core.io.buffer.DefaultDataBufferFactory;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Scheduler;
import reactor.core.scheduler.Schedulers;

import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Locale;
import java.util.UUID;

@Component
public class LocalFileStorageAdapter implements FileStoragePort {

    private static final Logger log = LoggerFactory.getLogger(LocalFileStorageAdapter.class);
    private static final int READ_BUFFER_SIZE = 65_536;
    private static final DefaultDataBufferFactory BUFFER_FACTORY = new DefaultDataBufferFactory();
    private static final Scheduler IO_SCHEDULER = Schedulers.boundedElastic();

    private final StorageConfig storageConfig;

    public LocalFileStorageAdapter(StorageConfig storageConfig) {
        this.storageConfig = storageConfig;
    }

    @Override
    public Mono<StorageResult> storeFile(Flux<byte[]> content, String filename, String tenantId) {
        String safeTenantId = sanitizeTenantId(tenantId);
        String storedFilename = UUID.randomUUID() + "_" + sanitizeFilename(filename);
        Path tenantDir = storageConfig.getTenantPath(safeTenantId);
        Path targetPath = tenantDir.resolve(storedFilename);
        Path normalizedBasePath = storageConfig.getBasePath().toAbsolutePath().normalize();
        Path normalizedTargetPath = targetPath.toAbsolutePath().normalize();

        if (!normalizedTargetPath.startsWith(normalizedBasePath)) {
            return Mono.error(new IllegalArgumentException("Invalid tenant ID: path traversal detected"));
        }

        return Mono.fromCallable(() -> {
                    Files.createDirectories(tenantDir);
                    ensureEnoughFreeSpace(tenantDir);
                    return targetPath;
                })
                .subscribeOn(IO_SCHEDULER)
                .flatMap(path -> writeFileAndComputeHash(content, path, storedFilename));
    }

    @Override
    public Flux<byte[]> readFile(Path filePath) {
        Path managedPath = assertManagedPath(filePath);

        return DataBufferUtils.read(managedPath, BUFFER_FACTORY, READ_BUFFER_SIZE)
                .map(buffer -> {
                    try {
                        byte[] bytes = new byte[buffer.readableByteCount()];
                        buffer.read(bytes);
                        return bytes;
                    } finally {
                        DataBufferUtils.release(buffer);
                    }
                });
    }

    @Override
    public Mono<Boolean> fileExists(Path filePath) {
        Path managedPath = assertManagedPath(filePath);

        return Mono.fromCallable(() -> Files.exists(managedPath))
                .subscribeOn(IO_SCHEDULER);
    }

    @Override
    public Mono<Void> deleteFile(Path filePath) {
        Path managedPath = assertManagedPath(filePath);

        return Mono.fromCallable(() -> {
            Files.deleteIfExists(managedPath);
            log.debug("Deleted file: {}", managedPath);
            return true;
        })
        .subscribeOn(IO_SCHEDULER)
        .onErrorResume(IOException.class, e -> {
            log.warn("Failed to delete file: {}", managedPath, e);
            return Mono.empty();
        })
        .then();
    }

    private Mono<StorageResult> writeFileAndComputeHash(Flux<byte[]> content, Path targetPath, String storedFilename) {
        return Mono.fromCallable(() -> MessageDigest.getInstance("SHA-256"))
                .subscribeOn(IO_SCHEDULER)
                .flatMap(digest ->
                        Mono.using(
                                () -> new BufferedOutputStream(
                                        Files.newOutputStream(targetPath,
                                                StandardOpenOption.CREATE, StandardOpenOption.WRITE,
                                                StandardOpenOption.TRUNCATE_EXISTING),
                                        262_144),
                                outputStream -> {
                                    long[] totalBytes = new long[1];
                                    long maxFileSize = storageConfig.getMaxFileSize();

                                    return content
                                            .publishOn(IO_SCHEDULER)
                                            .doOnNext(bytes -> {
                                                long nextSize = totalBytes[0] + bytes.length;
                                                if (nextSize > maxFileSize) {
                                                    throw new FileValidationException(
                                                            "File size " + nextSize + " bytes exceeds maximum allowed size of "
                                                                    + maxFileSize + " bytes"
                                                    );
                                                }

                                                try {
                                                    outputStream.write(bytes);
                                                    digest.update(bytes);
                                                    totalBytes[0] = nextSize;
                                                } catch (IOException e) {
                                                    throw new RuntimeException("Failed to write file chunk", e);
                                                }
                                            })
                                            .then(Mono.fromCallable(() -> {
                                                outputStream.flush();
                                                String hash = HexFormat.of().formatHex(digest.digest());
                                                return new StorageResult(storedFilename, targetPath.toString(), totalBytes[0], hash);
                                            }).subscribeOn(IO_SCHEDULER));
                                },
                                outputStream -> {
                                    try { outputStream.close(); } catch (IOException ignored) {}
                                }
                        )
                )
                .onErrorResume(error -> deletePartialFile(targetPath)
                        .then(Mono.error(mapStorageError(error, targetPath))));
    }

    private String sanitizeFilename(String filename) {
        return filename.replaceAll("[^a-zA-Z0-9._-]", "_");
    }

    private String sanitizeTenantId(String tenantId) {
        return tenantId.replaceAll("[^a-zA-Z0-9_-]", "_");
    }

    private Path assertManagedPath(Path filePath) {
        Path normalizedBasePath = storageConfig.getBasePath().toAbsolutePath().normalize();
        Path normalizedFilePath = filePath.toAbsolutePath().normalize();

        if (!normalizedFilePath.startsWith(normalizedBasePath)) {
            throw new IllegalArgumentException("File path is outside the managed storage area");
        }

        return normalizedFilePath;
    }

    private void ensureEnoughFreeSpace(Path storagePath) throws IOException {
        long usableSpace = Files.getFileStore(storagePath).getUsableSpace();

        if (usableSpace <= storageConfig.getMinFreeSpaceBytes()) {
            throw new StorageCapacityExceededException(
                    "Insufficient free disk space in storage area. Available=" + usableSpace
                            + " bytes, required reserve=" + storageConfig.getMinFreeSpaceBytes() + " bytes"
            );
        }
    }

    private Mono<Void> deletePartialFile(Path targetPath) {
        return Mono.fromRunnable(() -> {
                    try {
                        Files.deleteIfExists(targetPath);
                    } catch (IOException e) {
                        log.warn("Failed to delete partial file: {}", targetPath, e);
                    }
                })
                .subscribeOn(IO_SCHEDULER)
                .then();
    }

    private Throwable mapStorageError(Throwable error, Path targetPath) {
        Throwable rootCause = rootCauseOf(error);

        if (rootCause instanceof FileValidationException) {
            return rootCause;
        }

        if (rootCause instanceof StorageCapacityExceededException) {
            return rootCause;
        }

        if (isDiskFullError(rootCause)) {
            return new StorageCapacityExceededException(
                    "Failed to store file because the storage volume is out of free space: " + targetPath
            );
        }

        if (rootCause instanceof RuntimeException runtimeException) {
            return runtimeException;
        }

        return new RuntimeException("Failed to store file in local filesystem: " + targetPath, rootCause);
    }

    private Throwable rootCauseOf(Throwable error) {
        Throwable current = error;

        while (current.getCause() != null && current.getCause() != current) {
            current = current.getCause();
        }

        return current;
    }

    private boolean isDiskFullError(Throwable error) {
        String message = error.getMessage();
        if (message == null) {
            return false;
        }

        String normalizedMessage = message.toLowerCase(Locale.ROOT);
        return normalizedMessage.contains("no space left on device")
                || normalizedMessage.contains("not enough space on the disk")
                || normalizedMessage.contains("insufficient disk space");
    }
}
