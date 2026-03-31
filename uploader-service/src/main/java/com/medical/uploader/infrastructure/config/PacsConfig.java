package com.medical.uploader.infrastructure.config;

import com.medical.uploader.domain.model.PacsStorageType;
import com.medical.uploader.domain.port.PacsTransferPort;
import com.medical.uploader.infrastructure.pacs.DimsePacsTransferAdapter;
import com.medical.uploader.infrastructure.pacs.S3PacsTransferAdapter;
import com.medical.uploader.infrastructure.pacs.WadoRsPacsTransferAdapter;
import com.medical.uploader.infrastructure.pacs.WadoUriPacsTransferAdapter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.web.reactive.function.client.WebClient;

@Configuration
public class PacsConfig {

    private static final Logger log = LoggerFactory.getLogger(PacsConfig.class);

    @Value("${pacs.storage-type}")
    private String storageTypeConfig;

    @Bean
    @Primary
    public PacsTransferPort pacsTransferPort(
            @Autowired(required = false) S3PacsTransferAdapter s3Adapter,
            @Autowired(required = false) WadoRsPacsTransferAdapter wadoRsAdapter,
            @Autowired(required = false) WadoUriPacsTransferAdapter wadoUriAdapter,
            @Autowired(required = false) DimsePacsTransferAdapter dimseAdapter) {
        
        PacsStorageType storageType = PacsStorageType.fromConfigValue(storageTypeConfig);
        
        log.info("Configuring PACS transfer adapter for storage type: {}", storageType);
        
        return switch (storageType) {
            case S3 -> {
                if (s3Adapter == null) {
                    throw new IllegalStateException("S3 adapter not available for storage type: " + storageType);
                }
                yield s3Adapter;
            }
            case WADO_RS -> {
                if (wadoRsAdapter == null) {
                    throw new IllegalStateException("WADO-RS adapter not available for storage type: " + storageType);
                }
                yield wadoRsAdapter;
            }
            case WADO_URI -> {
                if (wadoUriAdapter == null) {
                    throw new IllegalStateException("WADO-URI adapter not available for storage type: " + storageType);
                }
                yield wadoUriAdapter;
            }
            case DIMSE -> {
                if (dimseAdapter == null) {
                    throw new IllegalStateException("DIMSE adapter not available for storage type: " + storageType);
                }
                yield dimseAdapter;
            }
        };
    }

    @Bean
    @ConditionalOnProperty(name = "pacs.storage-type", havingValue = "wado-rs")
    public WadoRsPacsTransferAdapter wadoRsPacsTransferAdapter(WebClient.Builder webClientBuilder) {
        return new WadoRsPacsTransferAdapter(webClientBuilder);
    }

    @Bean
    @ConditionalOnProperty(name = "pacs.storage-type", havingValue = "wado-uri")
    public WadoUriPacsTransferAdapter wadoUriPacsTransferAdapter(WebClient.Builder webClientBuilder) {
        return new WadoUriPacsTransferAdapter(webClientBuilder);
    }

    @Bean
    @ConditionalOnProperty(name = "pacs.storage-type", havingValue = "s3")
    public S3PacsTransferAdapter s3PacsTransferAdapter(software.amazon.awssdk.services.s3.S3AsyncClient s3Client) {
        return new S3PacsTransferAdapter(s3Client);
    }

    @Bean
    @ConditionalOnProperty(name = "pacs.storage-type", havingValue = "dimse")
    public DimsePacsTransferAdapter dimsePacsTransferAdapter(
            @Value("${pacs.dimse.calling-ae-title:UPLOADER}") String callingAeTitle) {
        return new DimsePacsTransferAdapter(callingAeTitle);
    }

    @Bean
    public WebClient.Builder webClientBuilder() {
        return WebClient.builder();
    }
}
