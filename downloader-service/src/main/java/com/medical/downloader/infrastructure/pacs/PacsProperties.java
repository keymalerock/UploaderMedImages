package com.medical.downloader.infrastructure.pacs;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "pacs.dicomweb")
public class PacsProperties {

    private String baseUrl;

    private RetrievalProtocol retrievalProtocol = RetrievalProtocol.WADO_RS;

    private String wadoUriBaseUrl;

    private int responseTimeoutSeconds = 30;

    private int connectionTimeoutSeconds = 5;

    private int maxInMemorySize = 67108864;

    private int maxInstancesPerStudy = 2000;

    private int retrievalConcurrency = 8;

    private int maxConcurrentDownloads = 5;

    private long maxMemoryBudgetBytes = 2L * 1024 * 1024 * 1024;

    private ZipCompression zipCompression = ZipCompression.STORED;

    private String localAeTitle = "DOWNLOADER_SCU";

    private String remoteAeTitle = "DCM4CHEE";

    private String remoteHost = "localhost";

    private int remotePort = 11112;

    private int maxAssociations = 4;

    public enum RetrievalProtocol {
        WADO_RS, WADO_URI, DIMSE
    }

    public enum ZipCompression {
        STORED, DEFLATED
    }

    public String getBaseUrl() { return baseUrl; }
    public void setBaseUrl(String baseUrl) { this.baseUrl = baseUrl; }

    public RetrievalProtocol getRetrievalProtocol() { return retrievalProtocol; }
    public void setRetrievalProtocol(RetrievalProtocol retrievalProtocol) { this.retrievalProtocol = retrievalProtocol; }

    public String getWadoUriBaseUrl() { return wadoUriBaseUrl; }
    public void setWadoUriBaseUrl(String wadoUriBaseUrl) { this.wadoUriBaseUrl = wadoUriBaseUrl; }

    public int getResponseTimeoutSeconds() { return responseTimeoutSeconds; }
    public void setResponseTimeoutSeconds(int responseTimeoutSeconds) { this.responseTimeoutSeconds = responseTimeoutSeconds; }

    public int getConnectionTimeoutSeconds() { return connectionTimeoutSeconds; }
    public void setConnectionTimeoutSeconds(int connectionTimeoutSeconds) { this.connectionTimeoutSeconds = connectionTimeoutSeconds; }

    public int getMaxInMemorySize() { return maxInMemorySize; }
    public void setMaxInMemorySize(int maxInMemorySize) { this.maxInMemorySize = maxInMemorySize; }

    public int getMaxInstancesPerStudy() { return maxInstancesPerStudy; }
    public void setMaxInstancesPerStudy(int maxInstancesPerStudy) { this.maxInstancesPerStudy = maxInstancesPerStudy; }

    public int getRetrievalConcurrency() { return retrievalConcurrency; }
    public void setRetrievalConcurrency(int retrievalConcurrency) { this.retrievalConcurrency = retrievalConcurrency; }

    public int getMaxConcurrentDownloads() { return maxConcurrentDownloads; }
    public void setMaxConcurrentDownloads(int maxConcurrentDownloads) { this.maxConcurrentDownloads = maxConcurrentDownloads; }

    public long getMaxMemoryBudgetBytes() { return maxMemoryBudgetBytes; }
    public void setMaxMemoryBudgetBytes(long maxMemoryBudgetBytes) { this.maxMemoryBudgetBytes = maxMemoryBudgetBytes; }

    public ZipCompression getZipCompression() { return zipCompression; }
    public void setZipCompression(ZipCompression zipCompression) { this.zipCompression = zipCompression; }

    public String getLocalAeTitle() { return localAeTitle; }
    public void setLocalAeTitle(String localAeTitle) { this.localAeTitle = localAeTitle; }

    public String getRemoteAeTitle() { return remoteAeTitle; }
    public void setRemoteAeTitle(String remoteAeTitle) { this.remoteAeTitle = remoteAeTitle; }

    public String getRemoteHost() { return remoteHost; }
    public void setRemoteHost(String remoteHost) { this.remoteHost = remoteHost; }

    public int getRemotePort() { return remotePort; }
    public void setRemotePort(int remotePort) { this.remotePort = remotePort; }

    public int getMaxAssociations() { return maxAssociations; }
    public void setMaxAssociations(int maxAssociations) { this.maxAssociations = maxAssociations; }
}
