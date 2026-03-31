package com.medical.downloader.adapter.in.web.dto;

import com.medical.common.domain.model.FileMetadata;

import java.time.Instant;
import java.util.UUID;

public record FileStatusResponse(
        UUID fileId,
        String tenantId,
        String originalFilename,
        String contentType,
        Long fileSize,
        String sha256Hash,
        String processingStatus,
        String scanStatus,
        String transferStatus,
        String pacsObjectKey,
        Integer retryCount,
        String errorMessage,
        Instant uploadedAt,
        Instant updatedAt
) {
    public static FileStatusResponse fromMetadata(FileMetadata m) {
        return new FileStatusResponse(
                m.getId(),
                m.getTenantId(),
                m.getOriginalFilename(),
                m.getContentType(),
                m.getFileSize(),
                m.getSha256Hash(),
                m.getProcessingStatus() != null ? m.getProcessingStatus().name() : null,
                m.getScanStatus() != null ? m.getScanStatus().name() : null,
                m.getTransferStatus() != null ? m.getTransferStatus().name() : null,
                m.getPacsObjectKey(),
                m.getRetryCount(),
                m.getErrorMessage(),
                m.getUploadedAt(),
                m.getUpdatedAt()
        );
    }
}
