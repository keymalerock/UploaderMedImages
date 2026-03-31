package com.medical.uploader.infrastructure.antivirus;

import com.medical.common.domain.model.ScanStatus;
import com.medical.uploader.domain.port.VirusScanPort;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import jakarta.annotation.PostConstruct;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

@Component
public class ClamAvAdapter implements VirusScanPort {

    private static final Logger log = LoggerFactory.getLogger(ClamAvAdapter.class);

    @Value("${antivirus.enabled:false}")
    private boolean enabled;

    @Value("${antivirus.clamav.host:localhost}")
    private String clamavHost;

    @Value("${antivirus.clamav.port:3310}")
    private int clamavPort;

    @Value("${antivirus.clamav.timeout-ms:120000}")
    private int timeoutMs;

    @Value("${antivirus.clamav.max-concurrent-scans:4}")
    private int maxConcurrentScans;

    private Semaphore scanSemaphore;

    private static final int CHUNK_SIZE = 8192;
    private static final reactor.core.scheduler.Scheduler IO_SCHEDULER =
            Schedulers.fromExecutor(Executors.newVirtualThreadPerTaskExecutor());

    @PostConstruct
    void init() {
        this.scanSemaphore = new Semaphore(Math.max(1, maxConcurrentScans), true);
        log.info("ClamAV adapter initialized: host={}, port={}, timeout={}ms, maxConcurrentScans={}",
                clamavHost, clamavPort, timeoutMs, maxConcurrentScans);
    }

    @Override
    public Mono<ScanResult> scan(Path filePath) {
        if (!enabled) {
            log.info("Antivirus scanning is disabled. Skipping scan for: {}", filePath);
            return Mono.just(new ScanResult(ScanStatus.SKIPPED, "Scanning disabled"));
        }

        return Mono.fromCallable(() -> {
                    if (!scanSemaphore.tryAcquire(timeoutMs, TimeUnit.MILLISECONDS)) {
                        log.warn("ClamAV scan semaphore timeout for {}", filePath);
                        return new ScanResult(ScanStatus.ERROR, "Scan queue full — too many concurrent scans");
                    }
                    try {
                        return performClamAvScan(filePath);
                    } finally {
                        scanSemaphore.release();
                    }
                })
                .subscribeOn(IO_SCHEDULER)
                .onErrorResume(e -> {
                    log.error("Virus scan error for {}: {}", filePath, e.getMessage(), e);
                    return Mono.just(new ScanResult(ScanStatus.ERROR, "Scan error: " + e.getMessage()));
                });
    }

    private ScanResult performClamAvScan(Path filePath) throws IOException {
        log.info("Starting ClamAV scan for: {}", filePath);

        if (!Files.exists(filePath)) {
            log.warn("File not found for ClamAV scan: {}", filePath);
            return new ScanResult(ScanStatus.ERROR, "File not found: " + filePath.getFileName());
        }

        try (Socket socket = new Socket(clamavHost, clamavPort)) {
            socket.setSoTimeout(timeoutMs);

            OutputStream out = socket.getOutputStream();
            out.write("zINSTREAM\0".getBytes());

            try (InputStream fileInput = Files.newInputStream(filePath)) {
                byte[] buffer = new byte[CHUNK_SIZE];
                int bytesRead;
                while ((bytesRead = fileInput.read(buffer)) != -1) {
                    out.write(intToByteArray(bytesRead));
                    out.write(buffer, 0, bytesRead);
                }
            }

            out.write(intToByteArray(0));
            out.flush();

            BufferedReader reader = new BufferedReader(new InputStreamReader(socket.getInputStream()));
            String response = reader.readLine();

            log.info("ClamAV response: {}", response);

            if (response == null) {
                return new ScanResult(ScanStatus.ERROR, "No response from ClamAV");
            }

            if (response.contains("OK") && !response.contains("FOUND")) {
                return new ScanResult(ScanStatus.CLEAN, response.trim());
            } else if (response.contains("FOUND")) {
                return new ScanResult(ScanStatus.INFECTED, response.trim());
            } else {
                return new ScanResult(ScanStatus.ERROR, "Unexpected response: " + response.trim());
            }
        }
    }

    private byte[] intToByteArray(int value) {
        return new byte[]{
                (byte) (value >> 24),
                (byte) (value >> 16),
                (byte) (value >> 8),
                (byte) value
        };
    }
}
