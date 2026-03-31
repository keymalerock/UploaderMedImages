package com.medical.downloader.adapter.in.web;

import com.medical.downloader.adapter.in.web.dto.FileStatusResponse;
import com.medical.downloader.application.usecase.FileStatusUseCase;
import com.medical.common.domain.model.AuditLog;
import com.medical.common.security.RequestIdentityResolver;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.UUID;

@RestController
@RequestMapping("/api/v1/files")
public class StatusController {

    private static final int MAX_PAGE_SIZE = 200;

    private final FileStatusUseCase fileStatusUseCase;
    private final RequestIdentityResolver requestIdentityResolver;

    public StatusController(FileStatusUseCase fileStatusUseCase,
                            RequestIdentityResolver requestIdentityResolver) {
        this.fileStatusUseCase = fileStatusUseCase;
        this.requestIdentityResolver = requestIdentityResolver;
    }

    @GetMapping("/status/{fileId}")
    public Mono<FileStatusResponse> getFileStatus(
            @PathVariable UUID fileId,
            ServerWebExchange exchange) {

        return requestIdentityResolver.resolve(exchange)
                .flatMap(identity -> fileStatusUseCase.getFileStatus(fileId, identity.tenantId()))
                .map(FileStatusResponse::fromMetadata);
    }

    @GetMapping
    public Flux<FileStatusResponse> listFiles(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "50") int size,
            ServerWebExchange exchange) {
        int safeSize = Math.max(1, Math.min(size, MAX_PAGE_SIZE));
        int safeOffset = Math.max(0, page) * safeSize;

        return requestIdentityResolver.resolve(exchange)
                .flatMapMany(identity -> fileStatusUseCase.listFiles(identity.tenantId(), safeSize, safeOffset))
                .map(FileStatusResponse::fromMetadata);
    }

    @GetMapping("/status/{fileId}/audit")
    public Flux<AuditLog> getAuditTrail(
            @PathVariable UUID fileId,
            ServerWebExchange exchange) {

        return requestIdentityResolver.resolve(exchange)
                .flatMapMany(identity -> fileStatusUseCase.getAuditTrail(fileId, identity.tenantId()));
    }
}
