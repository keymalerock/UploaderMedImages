package com.medical.uploader.adapter.in.web;

import static com.medical.common.util.LogSanitizer.sanitizeForLog;

import com.medical.uploader.adapter.in.web.dto.UploadResponse;
import com.medical.uploader.application.usecase.UploadFileUseCase;
import com.medical.common.security.RequestIdentity;
import com.medical.common.security.RequestIdentityResolver;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.codec.multipart.FilePart;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

@RestController
@RequestMapping("/api/v1/files")
public class UploadController {

    private static final Logger log = LoggerFactory.getLogger(UploadController.class);

    private final UploadFileUseCase uploadFileUseCase;
    private final RequestIdentityResolver requestIdentityResolver;
    private final int batchMaxConcurrency;

    public UploadController(UploadFileUseCase uploadFileUseCase,
                            RequestIdentityResolver requestIdentityResolver,
                            @Value("${upload.batch.max-concurrency:4}") int batchMaxConcurrency) {
        this.uploadFileUseCase = uploadFileUseCase;
        this.requestIdentityResolver = requestIdentityResolver;
        this.batchMaxConcurrency = Math.max(1, batchMaxConcurrency);
    }

    @PostMapping(value = "/upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.ACCEPTED)
    public Mono<UploadResponse> uploadFile(
            @RequestPart("file") FilePart filePart,
            ServerWebExchange exchange) {

        return requestIdentityResolver.resolve(exchange)
                .flatMap(identity -> uploadSingleFile(filePart, identity));
    }

    @PostMapping(value = "/upload/batch", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.ACCEPTED)
    public Flux<UploadResponse> uploadBatch(
            @RequestPart("files") Flux<FilePart> fileParts,
            ServerWebExchange exchange) {

        return requestIdentityResolver.resolve(exchange)
                .flatMapMany(identity -> {
                    log.info("Batch upload request received: tenant={}, user={}",
                            identity.tenantId(), identity.userId());

                    return fileParts
                            .flatMap(filePart -> uploadSingleFile(filePart, identity)
                                    .onErrorResume(e -> {
                                        String filename = filePart.filename();
                                        log.warn("Failed to upload file '{}': {}", sanitizeForLog(filename), e.getMessage());
                                        return Mono.just(UploadResponse.error(filename, e.getMessage()));
                                    }), batchMaxConcurrency);
                });
    }

    private Mono<UploadResponse> uploadSingleFile(FilePart filePart, RequestIdentity identity) {
        Flux<byte[]> content = toByteArrayFlux(filePart);
        String filename = filePart.filename();
        String contentType = resolveContentType(filePart);

        return uploadFileUseCase.execute(content, filename, contentType, identity.tenantId(), identity.userId())
                .map(UploadResponse::fromMetadata);
    }

    private Flux<byte[]> toByteArrayFlux(FilePart filePart) {
        return filePart.content().map(buffer -> {
            try {
                byte[] bytes = new byte[buffer.readableByteCount()];
                buffer.read(bytes);
                return bytes;
            } finally {
                DataBufferUtils.release(buffer);
            }
        });
    }

    private String resolveContentType(FilePart filePart) {
        MediaType mediaType = filePart.headers().getContentType();
        return mediaType != null ? mediaType.toString() : "application/octet-stream";
    }
}
