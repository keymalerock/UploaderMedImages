package com.medical.uploader.infrastructure.config;

import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

@Configuration
public class StorageConfig {

    private static final Logger log = LoggerFactory.getLogger(StorageConfig.class);

    @Value("${storage.local.base-path}")
    private String basePath;

    @Value("${storage.local.min-free-space-bytes:1073741824}")
    private long minFreeSpaceBytes;

    @Value("${storage.local.max-file-size:5368709120}")
    private long maxFileSize;

    @PostConstruct
    public void init() throws IOException {
        Path storagePath = Path.of(basePath);
        if (!Files.exists(storagePath)) {
            Files.createDirectories(storagePath);
            log.info("Created base storage directory: {}", storagePath.toAbsolutePath());
        }
    }

    public Path getBasePath() {
        return Path.of(basePath);
    }

    public Path getTenantPath(String tenantId) {
        return Path.of(basePath, tenantId);
    }

    public long getMinFreeSpaceBytes() {
        return minFreeSpaceBytes;
    }

    public long getMaxFileSize() {
        return maxFileSize;
    }
}
