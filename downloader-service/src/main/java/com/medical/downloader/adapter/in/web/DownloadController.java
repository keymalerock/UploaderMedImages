package com.medical.downloader.adapter.in.web;

import com.medical.downloader.application.usecase.DownloadFileUseCase;
import com.medical.downloader.application.usecase.DownloadFileUseCase.DownloadResult;
import com.medical.common.domain.model.FileMetadata;
import com.medical.common.security.RequestIdentityResolver;
import com.medical.downloader.infrastructure.metrics.DownloadMetrics;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DataBufferFactory;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/files")
public class DownloadController {

    private final DownloadFileUseCase downloadFileUseCase;
    private final RequestIdentityResolver requestIdentityResolver;
    private final DownloadMetrics downloadMetrics;

    public DownloadController(DownloadFileUseCase downloadFileUseCase,
                              RequestIdentityResolver requestIdentityResolver,
                              DownloadMetrics downloadMetrics) {
        this.downloadFileUseCase = downloadFileUseCase;
        this.requestIdentityResolver = requestIdentityResolver;
        this.downloadMetrics = downloadMetrics;
    }

    @GetMapping("/download/{fileId}")
    public Mono<ResponseEntity<Flux<DataBuffer>>> downloadFile(
            @PathVariable UUID fileId,
            ServerWebExchange exchange) {

        DataBufferFactory bufferFactory = exchange.getResponse().bufferFactory();
        return requestIdentityResolver.resolve(exchange)
                .flatMap(identity -> downloadFileUseCase.execute(fileId, identity.tenantId(), identity.userId()))
                .map(result -> toStreamingResponse(result, bufferFactory))
                .doOnSuccess(r -> downloadMetrics.recordFileDownload());
    }

    private ResponseEntity<Flux<DataBuffer>> toStreamingResponse(DownloadResult result, DataBufferFactory bufferFactory) {
        FileMetadata metadata = result.metadata();
        MediaType mediaType = MediaType.parseMediaType(
                metadata.getContentType() != null ? metadata.getContentType() : "application/octet-stream");

        Flux<DataBuffer> dataBufferStream = result.fileStream()
                .<DataBuffer>map(bufferFactory::wrap)
                .limitRate(16)
                .doOnDiscard(DataBuffer.class, DataBufferUtils::release);

        var builder = ResponseEntity.ok()
                .contentType(mediaType)
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment()
                                .filename(metadata.getOriginalFilename(), StandardCharsets.UTF_8)
                                .build()
                                .toString());

        if (metadata.getFileSize() != null) {
            builder.header(HttpHeaders.CONTENT_LENGTH, metadata.getFileSize().toString());
        }
        if (metadata.getSha256Hash() != null) {
            builder.header("X-File-Hash", metadata.getSha256Hash());
        }

        return builder.body(dataBufferStream);
    }
}
