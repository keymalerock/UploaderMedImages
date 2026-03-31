package com.medical.uploader.adapter.in.web.dto;

import com.medical.common.domain.model.FileMetadata;

import java.time.Instant;
import java.util.UUID;

public record UploadResponse(
        UUID fileId,
        String tenantId,
        String originalFilename,
        String contentType,
        Long fileSize,
        String processingStatus,
        Instant uploadedAt,
        String message
) {
    public static UploadResponse fromMetadata(FileMetadata metadata) {
        return new UploadResponse(
                metadata.getId(),
                metadata.getTenantId(),
                metadata.getOriginalFilename(),
                metadata.getContentType(),
                metadata.getFileSize(),
                metadata.getProcessingStatus() != null ? metadata.getProcessingStatus().name() : null,
                metadata.getUploadedAt(),
                "File uploaded successfully. Processing started."
        );
    }

    public static UploadResponse error(String filename, String errorMessage) {
        return new UploadResponse(
                null, null, filename, null, null, null, null,
                "Upload failed: " + errorMessage
        );
    }
}
