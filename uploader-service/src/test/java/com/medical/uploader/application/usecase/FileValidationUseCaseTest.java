package com.medical.uploader.application.usecase;

import com.medical.common.domain.exception.FileValidationException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import reactor.test.StepVerifier;

import static org.assertj.core.api.Assertions.assertThat;

class FileValidationUseCaseTest {

    private FileValidationUseCase validationUseCase;

    @BeforeEach
    void setUp() {
        validationUseCase = new FileValidationUseCase();
    }

    @Nested
    @DisplayName("validateFile")
    class ValidateFile {

        @ParameterizedTest
        @ValueSource(strings = {"scan.dcm", "image.dicom", "report.pdf", "archive.zip", "data.tar", "backup.tar.gz", "package.tgz"})
        @DisplayName("should accept allowed extensions")
        void shouldAcceptAllowedExtensions(String filename) {
            StepVerifier.create(validationUseCase.validateFile(filename, null))
                    .verifyComplete();
        }

        @ParameterizedTest
        @ValueSource(strings = {"script.exe", "page.html", "code.java", "image.jpg", "data.csv"})
        @DisplayName("should reject disallowed extensions")
        void shouldRejectDisallowedExtensions(String filename) {
            StepVerifier.create(validationUseCase.validateFile(filename, null))
                    .expectError(FileValidationException.class)
                    .verify();
        }

        @Test
        @DisplayName("should reject null filename")
        void shouldRejectNullFilename() {
            StepVerifier.create(validationUseCase.validateFile(null, null))
                    .expectError(FileValidationException.class)
                    .verify();
        }

        @Test
        @DisplayName("should reject blank filename")
        void shouldRejectBlankFilename() {
            StepVerifier.create(validationUseCase.validateFile("   ", null))
                    .expectError(FileValidationException.class)
                    .verify();
        }

        @Test
        @DisplayName("should reject filename longer than 255 characters")
        void shouldRejectTooLongFilename() {
            String filename = "a".repeat(252) + ".dcm";

            StepVerifier.create(validationUseCase.validateFile(filename, null))
                    .expectError(FileValidationException.class)
                    .verify();
        }

        @Test
        @DisplayName("should reject filename with control characters")
        void shouldRejectFilenameWithControlCharacters() {
            StepVerifier.create(validationUseCase.validateFile("scan\n.dcm", null))
                    .expectError(FileValidationException.class)
                    .verify();
        }

        @ParameterizedTest
        @ValueSource(strings = {"../etc/passwd", "folder/file.dcm", "folder\\file.dcm"})
        @DisplayName("should reject path traversal attempts")
        void shouldRejectPathTraversal(String filename) {
            StepVerifier.create(validationUseCase.validateFile(filename, null))
                    .expectError(FileValidationException.class)
                    .verify();
        }

        @ParameterizedTest
        @ValueSource(strings = {"000001", "CT00042", "MR_SERIES_001", "DICOM_FILE_001"})
        @DisplayName("should accept extensionless DICOM files with DICOM content type")
        void shouldAcceptExtensionlessDicomFiles(String filename) {
            StepVerifier.create(validationUseCase.validateFile(filename, "application/octet-stream"))
                    .verifyComplete();
        }

        @Test
        @DisplayName("should reject extensionless files with non-DICOM content type")
        void shouldRejectExtensionlessNonDicomContentType() {
            StepVerifier.create(validationUseCase.validateFile("000001", "text/plain"))
                    .expectError(FileValidationException.class)
                    .verify();
        }

        @Test
        @DisplayName("should reject extensionless files without content type")
        void shouldRejectExtensionlessNoContentType() {
            StepVerifier.create(validationUseCase.validateFile("000001", null))
                    .expectError(FileValidationException.class)
                    .verify();
        }

        @Test
        @DisplayName("should accept extensionless DICOM with application/dicom content type")
        void shouldAcceptExtensionlessDicomWithDicomContentType() {
            StepVerifier.create(validationUseCase.validateFile("000001", "application/dicom"))
                    .verifyComplete();
        }

        @Test
        @DisplayName("should accept extensionless DICOM with application/octet-stream")
        void shouldAcceptExtensionlessDicomWithOctetStream() {
            StepVerifier.create(validationUseCase.validateFile("CT00042", "application/octet-stream"))
                    .verifyComplete();
        }
    }

    @Nested
    @DisplayName("validateFileSize")
    class ValidateFileSize {

        @Test
        @DisplayName("should accept valid file size")
        void shouldAcceptValidSize() {
            StepVerifier.create(validationUseCase.validateFileSize(1024 * 1024))
                    .verifyComplete();
        }

        @Test
        @DisplayName("should reject negative file size")
        void shouldRejectNegativeFileSize() {
            StepVerifier.create(validationUseCase.validateFileSize(-1))
                    .expectError(FileValidationException.class)
                    .verify();
        }

        @Test
        @DisplayName("should reject empty file")
        void shouldRejectEmptyFile() {
            StepVerifier.create(validationUseCase.validateFileSize(0))
                    .expectError(FileValidationException.class)
                    .verify();
        }

        @Test
        @DisplayName("should reject file exceeding maximum size")
        void shouldRejectOversizedFile() {
            StepVerifier.create(validationUseCase.validateFileSize(6L * 1024 * 1024 * 1024))
                    .expectError(FileValidationException.class)
                    .verify();
        }

        @Test
        @DisplayName("should accept exactly the default maximum size (5GB)")
        void shouldAcceptExactMaxSize() {
            StepVerifier.create(validationUseCase.validateFileSize(5368709120L))
                    .verifyComplete();
        }
    }

    @Nested
    @DisplayName("validateMimeType")
    class ValidateMimeType {

        @Test
        @DisplayName("should accept correct MIME type for extension")
        void shouldAcceptCorrectMimeForExtension() {
            StepVerifier.create(validationUseCase.validateMimeType("scan.pdf", "application/pdf"))
                    .verifyComplete();
        }

        @Test
        @DisplayName("should accept MIME type with parameters")
        void shouldAcceptMimeTypeWithParameters() {
            StepVerifier.create(validationUseCase.validateMimeType("scan.pdf", "application/pdf; charset=utf-8"))
                    .verifyComplete();
        }

        @Test
        @DisplayName("should reject incorrect MIME type for extension")
        void shouldRejectIncorrectMimeForExtension() {
            StepVerifier.create(validationUseCase.validateMimeType("scan.pdf", "text/plain"))
                    .expectError(FileValidationException.class)
                    .verify();
        }

        @Test
        @DisplayName("should accept extensionless DICOM with compatible MIME")
        void shouldAcceptExtensionlessDicomMime() {
            StepVerifier.create(validationUseCase.validateMimeType("000001", "application/octet-stream"))
                    .verifyComplete();
        }

        @Test
        @DisplayName("should reject extensionless file with incompatible MIME")
        void shouldRejectExtensionlessBadMime() {
            StepVerifier.create(validationUseCase.validateMimeType("000001", "text/html"))
                    .expectError(FileValidationException.class)
                    .verify();
        }
    }

    }
