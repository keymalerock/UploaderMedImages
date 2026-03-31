package com.medical.uploader.application.usecase;

import com.medical.uploader.domain.port.FileMetadataRepository;
import com.medical.uploader.infrastructure.config.StorageConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import reactor.core.scheduler.Schedulers;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Duration;
import java.time.Instant;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;
import java.util.stream.Stream;

@Component
public class OrphanCleanupUseCase {

    private static final Logger log = LoggerFactory.getLogger(OrphanCleanupUseCase.class);

    private final FileMetadataRepository repository;
    private final StorageConfig storageConfig;
    private final AtomicBoolean cleanupInProgress = new AtomicBoolean(false);

    @Value("${cleanup.orphan.grace-period-minutes:30}")
    private int gracePeriodMinutes;

    @Value("${cleanup.orphan.enabled:true}")
    private boolean enabled;

    public OrphanCleanupUseCase(FileMetadataRepository repository, StorageConfig storageConfig) {
        this.repository = repository;
        this.storageConfig = storageConfig;
    }

    @Scheduled(fixedDelayString = "${cleanup.orphan.interval-ms:3600000}", initialDelay = 120000)
    public void cleanupOrphanedFiles() {
        if (!enabled) {
            return;
        }

        if (!cleanupInProgress.compareAndSet(false, true)) {
            log.debug("Orphan cleanup already in progress, skipping");
            return;
        }

        log.info("Starting orphan file cleanup (gracePeriod={}min)", gracePeriodMinutes);

        repository.findAllLocalPaths()
                .collect(Collectors.toSet())
                .flatMap(knownPaths ->
                        reactor.core.publisher.Mono.fromCallable(() -> deleteOrphans(knownPaths))
                                .subscribeOn(Schedulers.boundedElastic()))
                .doOnSuccess(result -> log.info("Orphan cleanup complete: scanned={}, deleted={}", result[0], result[1]))
                .doOnError(e -> log.error("Orphan cleanup failed: {}", e.getMessage(), e))
                .doFinally(signal -> cleanupInProgress.set(false))
                .subscribe();
    }

    private int[] deleteOrphans(Set<String> knownPaths) {
        Path basePath = storageConfig.getBasePath().toAbsolutePath().normalize();
        if (!Files.exists(basePath)) {
            log.debug("Base storage path does not exist, skipping cleanup");
            return new int[]{0, 0};
        }

        Instant cutoff = Instant.now().minus(Duration.ofMinutes(gracePeriodMinutes));
        int deleted = 0;
        int scanned = 0;

        try (Stream<Path> files = Files.walk(basePath).filter(Files::isRegularFile)) {
            for (Path file : (Iterable<Path>) files::iterator) {
                scanned++;
                String absolutePath = file.toAbsolutePath().normalize().toString();

                if (knownPaths.contains(absolutePath)) {
                    continue;
                }

                try {
                    BasicFileAttributes attrs = Files.readAttributes(file, BasicFileAttributes.class);
                    if (attrs.creationTime().toInstant().isAfter(cutoff)) {
                        continue;
                    }

                    Files.delete(file);
                    deleted++;
                    log.debug("Deleted orphan file: {}", absolutePath);
                } catch (IOException e) {
                    log.warn("Failed to process orphan file {}: {}", absolutePath, e.getMessage());
                }
            }
        } catch (IOException e) {
            log.error("Failed to walk storage directory: {}", e.getMessage(), e);
        }

        return new int[]{scanned, deleted};
    }
}
