package com.medical.uploader.application.usecase;

import com.medical.common.domain.exception.FileValidationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

import java.util.Locale;
import java.util.Map;
import java.util.Set;

@Service
public class FileValidationUseCase {

    private static final Logger log = LoggerFactory.getLogger(FileValidationUseCase.class);

    private static final Set<String> ALLOWED_EXTENSIONS = Set.of(
            "dcm", "dicom", "pdf", "zip", "tar", "tar.gz", "tgz"
    );

    private static final Set<String> DICOM_MIME_TYPES = Set.of(
            "application/dicom", "application/octet-stream"
    );

    private static final Map<String, Set<String>> EXTENSION_MIME_MAP = Map.of(
            "dcm", Set.of("application/dicom", "application/octet-stream"),
            "dicom", Set.of("application/dicom", "application/octet-stream"),
            "pdf", Set.of("application/pdf"),
            "zip", Set.of("application/zip", "application/x-zip-compressed"),
            "tar", Set.of("application/x-tar"),
            "tar.gz", Set.of("application/gzip", "application/x-gzip"),
            "tgz", Set.of("application/gzip", "application/x-gzip")
    );

    private static final int MAX_FILENAME_LENGTH = 255;

    @Value("${storage.local.max-file-size:5368709120}")
    private long maxFileSize = 5368709120L;

    public Mono<Void> validateFile(String filename, String contentType) {
        return Mono.defer(() -> {
            if (filename == null || filename.isBlank()) {
                return Mono.error(new FileValidationException("Filename is required"));
            }

            if (filename.length() > MAX_FILENAME_LENGTH) {
                return Mono.error(new FileValidationException(
                        "Filename exceeds maximum allowed length of " + MAX_FILENAME_LENGTH + " characters"));
            }

            if (filename.chars().anyMatch(Character::isISOControl)) {
                return Mono.error(new FileValidationException("Filename contains control characters"));
            }

            if (".".equals(filename) || "..".equals(filename)) {
                return Mono.error(new FileValidationException("Invalid filename"));
            }

            if (filename.contains("..") || filename.contains("/") || filename.contains("\\")) {
                return Mono.error(new FileValidationException("Invalid filename: path traversal detected"));
            }

            String extension = extractExtension(filename);

            if (extension == null) {
                if (isPossibleDicomByContentType(contentType)) {
                    log.debug("File without extension accepted as potential DICOM: {}", filename);
                    return Mono.empty();
                }
                return Mono.error(new FileValidationException(
                        "File '" + filename + "' has no extension. Files without extension are only accepted if they are DICOM files."));
            }

            if (!ALLOWED_EXTENSIONS.contains(extension)) {
                return Mono.error(new FileValidationException(
                        "File extension '" + extension + "' is not allowed. Allowed: " + ALLOWED_EXTENSIONS));
            }

            log.debug("File validation passed for: {}", filename);
            return Mono.empty();
        });
    }

    public Mono<Void> validateFileSize(long fileSize) {
        return Mono.defer(() -> {
            if (fileSize < 0) {
                return Mono.error(new FileValidationException("File size cannot be negative"));
            }
            if (fileSize > maxFileSize) {
                return Mono.error(new FileValidationException(
                        "File size " + fileSize + " bytes exceeds maximum allowed size of " + maxFileSize + " bytes"));
            }
            if (fileSize == 0) {
                return Mono.error(new FileValidationException("Empty files are not allowed"));
            }
            return Mono.empty();
        });
    }

    public Mono<Void> validateMimeType(String filename, String detectedMimeType) {
        return Mono.defer(() -> {
            String extension = extractExtension(filename);
            String normalizedMimeType = normalizeMimeType(detectedMimeType);
            if (extension == null) {
                if (normalizedMimeType.isBlank() || "application/octet-stream".equals(normalizedMimeType)) {
                    return Mono.empty();
                }

                if (!DICOM_MIME_TYPES.contains(normalizedMimeType)) {
                    return Mono.error(new FileValidationException(
                            "Extensionless file has MIME type '" + detectedMimeType + "', expected DICOM-compatible type"));
                }
                return Mono.empty();
            }

            if (normalizedMimeType.isBlank() || "application/octet-stream".equals(normalizedMimeType)) {
                return Mono.empty();
            }

            Set<String> allowedMimes = EXTENSION_MIME_MAP.get(extension);
            if (allowedMimes != null && !allowedMimes.contains(normalizedMimeType)) {
                return Mono.error(new FileValidationException(
                        "MIME type '" + detectedMimeType + "' does not match expected types for extension '" + extension + "'"));
            }
            return Mono.empty();
        });
    }

    private String extractExtension(String filename) {
        if (filename.toLowerCase(Locale.ROOT).endsWith(".tar.gz")) {
            return "tar.gz";
        }
        int lastDot = filename.lastIndexOf('.');
        if (lastDot == -1 || lastDot == filename.length() - 1) {
            return null;
        }
        return filename.substring(lastDot + 1).toLowerCase(Locale.ROOT);
    }

    private boolean isPossibleDicomByContentType(String contentType) {
        return DICOM_MIME_TYPES.contains(normalizeMimeType(contentType));
    }

    private String normalizeMimeType(String contentType) {
        if (contentType == null || contentType.isBlank()) {
            return "";
        }

        int parameterSeparator = contentType.indexOf(';');
        String value = parameterSeparator >= 0 ? contentType.substring(0, parameterSeparator) : contentType;
        return value.trim().toLowerCase(Locale.ROOT);
    }
}
