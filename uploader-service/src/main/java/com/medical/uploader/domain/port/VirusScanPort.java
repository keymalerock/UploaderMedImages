package com.medical.uploader.domain.port;

import com.medical.common.domain.model.ScanStatus;
import reactor.core.publisher.Mono;

import java.nio.file.Path;

public interface VirusScanPort {

    Mono<ScanResult> scan(Path filePath);

    record ScanResult(ScanStatus status, String message) {}
}
