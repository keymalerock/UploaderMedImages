package com.medical.uploader.domain.model;

public enum PacsStorageType {
    S3("s3"),
    WADO_RS("wado-rs"),
    WADO_URI("wado-uri"),
    DIMSE("dimse");
    
    private final String configValue;
    
    PacsStorageType(String configValue) {
        this.configValue = configValue;
    }
    
    public String getConfigValue() {
        return configValue;
    }
    
    public static PacsStorageType fromConfigValue(String value) {
        if (value == null) {
            return S3; // default
        }
        
        String normalizedValue = value.toLowerCase().trim();
        for (PacsStorageType type : values()) {
            if (type.configValue.equals(normalizedValue)) {
                return type;
            }
        }
        
        throw new IllegalArgumentException("Unknown PACS storage type: " + value + 
                ". Valid values are: s3, wado-rs, wado-uri, dimse");
    }
}
