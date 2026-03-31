package com.medical.downloader.infrastructure.metrics;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;

import org.springframework.stereotype.Component;

@Component
public class DownloadMetrics {

    private final AtomicInteger activePacsDownloads = new AtomicInteger(0);
    private final Timer pacsDownloadDuration;
    private final DistributionSummary pacsDownloadInstances;
    private final Counter pacsDownloadSuccess;
    private final Counter pacsDownloadFailure;
    private final Counter fileDownloads;

    public DownloadMetrics(MeterRegistry registry) {
        registry.gauge("download.pacs.active", activePacsDownloads);

        this.pacsDownloadDuration = Timer.builder("download.pacs.duration")
                .description("PACS study ZIP download duration")
                .publishPercentiles(0.5, 0.95, 0.99)
                .register(registry);

        this.pacsDownloadInstances = DistributionSummary.builder("download.pacs.instances")
                .description("DICOM instances per study download")
                .publishPercentiles(0.5, 0.95, 0.99)
                .register(registry);

        this.pacsDownloadSuccess = Counter.builder("download.pacs")
                .description("PACS study download outcomes")
                .tag("result", "success")
                .register(registry);

        this.pacsDownloadFailure = Counter.builder("download.pacs")
                .description("PACS study download outcomes")
                .tag("result", "failure")
                .register(registry);

        this.fileDownloads = Counter.builder("download.files")
                .description("Total file downloads from storage")
                .register(registry);
    }

    public void pacsDownloadStarted() {
        activePacsDownloads.incrementAndGet();
    }

    public void pacsDownloadCompleted(Duration duration, int instanceCount) {
        activePacsDownloads.decrementAndGet();
        pacsDownloadSuccess.increment();
        pacsDownloadDuration.record(duration);
        pacsDownloadInstances.record(instanceCount);
    }

    public void pacsDownloadFailed() {
        activePacsDownloads.decrementAndGet();
        pacsDownloadFailure.increment();
    }

    public void recordFileDownload() {
        fileDownloads.increment();
    }
}
