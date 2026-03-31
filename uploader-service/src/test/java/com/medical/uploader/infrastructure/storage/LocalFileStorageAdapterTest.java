package com.medical.uploader.infrastructure.storage;

import com.medical.common.domain.exception.StorageCapacityExceededException;
import com.medical.uploader.infrastructure.config.StorageConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

class LocalFileStorageAdapterTest {

    @TempDir
    Path tempDir;

    private LocalFileStorageAdapter adapter;

    @BeforeEach
    void setUp() {
        StorageConfig config = new TestStorageConfig(tempDir);
        adapter = new LocalFileStorageAdapter(config);
    }

    @Test
    @DisplayName("should store file and return StorageResult with SHA-256 hash")
    void shouldStoreFileAndReturnResult() {
        byte[] content = "DICOM file content for testing".getBytes(StandardCharsets.UTF_8);

        StepVerifier.create(adapter.storeFile(Flux.just(content), "scan.dcm", "tenant-1"))
                .assertNext(result -> {
                    assertThat(result.storedFilename()).contains("scan.dcm");
                    assertThat(result.fileSize()).isEqualTo(content.length);
                    assertThat(result.sha256Hash()).isNotBlank();
                    assertThat(result.sha256Hash()).hasSize(64);
                    assertThat(Files.exists(Path.of(result.localPath()))).isTrue();
                })
                .verifyComplete();
    }

    @Test
    @DisplayName("should create tenant directory if it does not exist")
    void shouldCreateTenantDirectory() {
        byte[] content = "test".getBytes();

        Path tenantDir = tempDir.resolve("tenant-1");
        assertThat(Files.exists(tenantDir)).isFalse();

        StepVerifier.create(adapter.storeFile(Flux.just(content), "file.dcm", "tenant-1"))
                .assertNext(result -> assertThat(Files.exists(tenantDir)).isTrue())
                .verifyComplete();
    }

    @Test
    @DisplayName("should sanitize filename")
    void shouldSanitizeFilename() {
        byte[] content = "data".getBytes();

        StepVerifier.create(adapter.storeFile(Flux.just(content), "my file (1).dcm", "tenant-1"))
                .assertNext(result -> {
                    assertThat(result.storedFilename()).doesNotContain(" ");
                    assertThat(result.storedFilename()).doesNotContain("(");
                    assertThat(result.storedFilename()).doesNotContain(")");
                })
                .verifyComplete();
    }

    @Test
    @DisplayName("should detect file existence")
    void shouldDetectFileExists() throws IOException {
        Path testFile = tempDir.resolve("exists.txt");
        Files.writeString(testFile, "content");

        StepVerifier.create(adapter.fileExists(testFile))
                .assertNext(exists -> assertThat(exists).isTrue())
                .verifyComplete();

        StepVerifier.create(adapter.fileExists(tempDir.resolve("nonexistent.txt")))
                .assertNext(exists -> assertThat(exists).isFalse())
                .verifyComplete();
    }

    @Test
    @DisplayName("should read file as Flux of byte arrays")
    void shouldReadFileAsFlux() throws IOException {
        Path testFile = tempDir.resolve("readable.txt");
        Files.writeString(testFile, "Hello World");

        StepVerifier.create(
                adapter.readFile(testFile)
                        .reduce(new byte[0], (acc, chunk) -> {
                            byte[] merged = new byte[acc.length + chunk.length];
                            System.arraycopy(acc, 0, merged, 0, acc.length);
                            System.arraycopy(chunk, 0, merged, acc.length, chunk.length);
                            return merged;
                        })
                        .map(bytes -> new String(bytes, StandardCharsets.UTF_8))
        )
                .assertNext(content -> assertThat(content).isEqualTo("Hello World"))
                .verifyComplete();
    }

    @Test
    @DisplayName("should store large multi-chunk content without aggregating upfront")
    void shouldStoreLargeMultiChunkContent() {
        byte[] chunk = new byte[8192];
        Flux<byte[]> content = Flux.range(0, 512)
                .map(index -> chunk.clone());

        StepVerifier.create(adapter.storeFile(content, "series.dcm", "tenant-1"))
                .assertNext(result -> {
                    assertThat(result.fileSize()).isEqualTo(8192L * 512);
                    assertThat(Files.exists(Path.of(result.localPath()))).isTrue();
                })
                .verifyComplete();
    }

    @Test
    @DisplayName("should delete file")
    void shouldDeleteFile() throws IOException {
        Path testFile = tempDir.resolve("deleteme.txt");
        Files.writeString(testFile, "to be deleted");

        StepVerifier.create(adapter.deleteFile(testFile))
                .verifyComplete();

        assertThat(Files.exists(testFile)).isFalse();
    }

    @Test
    @DisplayName("should handle deletion of non-existent file without error")
    void shouldHandleDeleteNonExistent() {
        StepVerifier.create(adapter.deleteFile(tempDir.resolve("ghost.txt")))
                .verifyComplete();
    }

    @Test
    @DisplayName("should sanitize tenantId to prevent path traversal")
    void shouldPreventPathTraversalInTenantId() {
        byte[] content = "data".getBytes();

        StepVerifier.create(adapter.storeFile(Flux.just(content), "scan.dcm", "../../../etc"))
                .assertNext(result -> {
                    assertThat(result.localPath()).doesNotContain("..");
                    assertThat(Path.of(result.localPath()).normalize()
                            .startsWith(tempDir.normalize())).isTrue();
                })
                .verifyComplete();
    }

    @Test
    @DisplayName("should fail when storage reserve threshold is higher than available disk space")
    void shouldFailWhenStorageReserveIsTooHigh() {
        LocalFileStorageAdapter constrainedAdapter = new LocalFileStorageAdapter(
                new TestStorageConfig(tempDir, Long.MAX_VALUE)
        );

        StepVerifier.create(constrainedAdapter.storeFile(Flux.just("data".getBytes()), "scan.dcm", "tenant-1"))
                .expectError(StorageCapacityExceededException.class)
                .verify();
    }

    @Test
    @DisplayName("should delete partially written file when upstream content fails")
    void shouldDeletePartialFileWhenUpstreamFails() throws IOException {
        Path tenantDir = tempDir.resolve("tenant-1");
        Flux<byte[]> brokenContent = Flux.concat(
                Flux.just("partial".getBytes(StandardCharsets.UTF_8)),
                Mono.error(new RuntimeException("upstream failure"))
        );

        StepVerifier.create(adapter.storeFile(brokenContent, "scan.dcm", "tenant-1"))
                .expectError(RuntimeException.class)
                .verify();

        assertThat(Files.exists(tenantDir)).isTrue();
        try (var paths = Files.list(tenantDir)) {
            assertThat(paths.toList()).isEmpty();
        }
    }

    // Test-specific StorageConfig implementation to avoid mocking issues
    private static class TestStorageConfig extends StorageConfig {
        private final Path basePath;
        private final long minFreeSpaceBytes;
        private final long maxFileSize;

        public TestStorageConfig(Path basePath) {
            this(basePath, 0L, Long.MAX_VALUE);
        }

        public TestStorageConfig(Path basePath, long minFreeSpaceBytes) {
            this(basePath, minFreeSpaceBytes, Long.MAX_VALUE);
        }

        public TestStorageConfig(Path basePath, long minFreeSpaceBytes, long maxFileSize) {
            this.basePath = basePath;
            this.minFreeSpaceBytes = minFreeSpaceBytes;
            this.maxFileSize = maxFileSize;
        }

        @Override
        public Path getBasePath() {
            return basePath;
        }

        @Override
        public Path getTenantPath(String tenantId) {
            return basePath.resolve(tenantId);
        }

        @Override
        public long getMinFreeSpaceBytes() {
            return minFreeSpaceBytes;
        }

        @Override
        public long getMaxFileSize() {
            return maxFileSize;
        }
    }
}
