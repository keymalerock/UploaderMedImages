package com.medical.uploader.infrastructure.pacs;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.reactive.function.client.WebClient;

public class WadoRsPacsTransferAdapter extends AbstractStowRsTransferAdapter {

    @Value("${pacs.wado-rs.base-url}")
    private String baseUrl;

    @Value("${pacs.wado-rs.auth-token:}")
    private String authToken;

    @Value("${pacs.wado-rs.timeout-ms:120000}")
    private int timeoutMs;

    @Value("${pacs.transfer.max-retries:2}")
    private int maxRetries;

    public WadoRsPacsTransferAdapter(WebClient.Builder webClientBuilder) {
        super(webClientBuilder, "WADO-RS");
    }

    @Override
    protected String getBaseUrl() { return baseUrl; }

    @Override
    protected String getAuthToken() { return authToken; }

    @Override
    protected int getTimeoutMs() { return timeoutMs; }

    @Override
    protected int getMaxRetries() { return maxRetries; }
}
