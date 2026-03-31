package com.medical.downloader.infrastructure.pacs;

import com.medical.common.domain.exception.FileNotFoundException;
import com.medical.common.domain.exception.PacsException;
import com.medical.downloader.domain.port.PacsTransferPort;
import com.medical.downloader.infrastructure.resilience.PacsCircuitBreaker;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import software.amazon.awssdk.core.async.AsyncResponseTransformer;
import software.amazon.awssdk.services.s3.S3AsyncClient;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.S3Exception;

import java.nio.ByteBuffer;

@Component
public class S3PacsTransferAdapter implements PacsTransferPort {

    private static final Logger log = LoggerFactory.getLogger(S3PacsTransferAdapter.class);

    private final S3AsyncClient s3Client;
    private final String bucket;
    private final PacsCircuitBreaker circuitBreaker;

    public S3PacsTransferAdapter(S3AsyncClient s3Client,
                                 @Value("${pacs.s3.bucket}") String bucket,
                                 PacsCircuitBreaker circuitBreaker) {
        this.s3Client = s3Client;
        this.bucket = bucket;
        this.circuitBreaker = circuitBreaker;
    }

    @Override
    public Flux<byte[]> fetchFile(String objectKey) {
        log.info("Fetching file from PACS S3: bucket={}, key={}", bucket, objectKey);

        GetObjectRequest request = GetObjectRequest.builder()
                .bucket(bucket)
                .key(objectKey)
                .build();

        return Mono.fromFuture(() ->
                        s3Client.getObject(request, AsyncResponseTransformer.toPublisher()))
                .transformDeferred(circuitBreaker.applyS3CircuitBreaker())
                .flatMapMany(publisher -> Flux.from(publisher)
                        .map(byteBuffer -> {
                            byte[] bytes = new byte[byteBuffer.remaining()];
                            byteBuffer.get(bytes);
                            return bytes;
                        })
                        .limitRate(16))
                .onErrorMap(NoSuchKeyException.class, e ->
                        new FileNotFoundException(objectKey))
                .onErrorMap(S3Exception.class, e ->
                        new PacsException(PacsException.ErrorType.UNAVAILABLE,
                                "S3 error fetching file '" + objectKey + "': " + e.getMessage(), e))
                .onErrorMap(e -> !(e instanceof com.medical.common.domain.exception.DomainException), e ->
                        new PacsException(PacsException.ErrorType.PROTOCOL_ERROR,
                                "Failed to fetch file '" + objectKey + "': " + e.getMessage(), e));
    }
}
