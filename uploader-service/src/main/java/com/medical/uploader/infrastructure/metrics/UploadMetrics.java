package com.medical.uploader.infrastructure.metrics;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.stereotype.Component;

import java.time.Duration;

@Component
public class UploadMetrics {

    private final Counter uploadsSuccess;
    private final Counter uploadsFailure;
    private final Timer scanDuration;
    private final Counter transferSuccess;
    private final Counter transferFailure;
    private final Timer transferDuration;

    public UploadMetrics(MeterRegistry registry) {
        this.uploadsSuccess = Counter.builder("upload.files")
                .description("Total file uploads")
                .tag("result", "success")
                .register(registry);

        this.uploadsFailure = Counter.builder("upload.files")
                .description("Total file uploads")
                .tag("result", "failure")
                .register(registry);

        this.scanDuration = Timer.builder("upload.scan.duration")
                .description("Virus scan latency")
                .publishPercentiles(0.5, 0.95, 0.99)
                .register(registry);

        this.transferSuccess = Counter.builder("upload.transfer")
                .description("PACS transfer outcomes")
                .tag("result", "success")
                .register(registry);

        this.transferFailure = Counter.builder("upload.transfer")
                .description("PACS transfer outcomes")
                .tag("result", "failure")
                .register(registry);

        this.transferDuration = Timer.builder("upload.transfer.duration")
                .description("PACS transfer latency")
                .publishPercentiles(0.5, 0.95, 0.99)
                .register(registry);
    }

    public void recordUploadSuccess() {
        uploadsSuccess.increment();
    }

    public void recordUploadFailure() {
        uploadsFailure.increment();
    }

    public void recordScanDuration(Duration duration) {
        scanDuration.record(duration);
    }

    public void recordTransferSuccess(Duration duration) {
        transferSuccess.increment();
        transferDuration.record(duration);
    }

    public void recordTransferFailure() {
        transferFailure.increment();
    }
}
