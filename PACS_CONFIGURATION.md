# PACS Storage Configuration

This document explains how to configure the uploader service to use different PACS storage backends.

## Environment Variables

### Primary Configuration
- `PACS_STORAGE_TYPE` - Storage backend to use (required)
  - `s3` - S3-compatible object storage (MinIO, AWS S3)
  - `wado-rs` - Direct upload to PACS via STOW-RS (DICOMweb RESTful)
  - `wado-uri` - Direct upload to PACS via STOW-RS (uses WADO-URI base URL)
  - `dimse` - Direct upload to PACS via DICOM networking (NOT IMPLEMENTED)

### S3 Storage (when PACS_STORAGE_TYPE=s3)
```bash
PACS_S3_ENDPOINT=http://localhost:9000          # MinIO endpoint (empty for AWS)
PACS_S3_REGION=us-east-1
PACS_S3_ACCESS_KEY=changeme
PACS_S3_SECRET_KEY=changeme
PACS_S3_BUCKET=uploader-pacs
PACS_S3_PATH_STYLE=true                          # true for MinIO, false for AWS
```

### Direct PACS Upload (when PACS_STORAGE_TYPE=wado-rs)
```bash
PACS_WADO_RS_BASE_URL=http://localhost:8032/dcm4chee-arc/aets/DCM4CHEE/rs
PACS_WADO_RS_AUTH_TOKEN=                          # Optional Bearer token
PACS_WADO_RS_TIMEOUT_MS=120000
PACS_WADO_RS_POOL_SIZE=10
```

### Direct PACS Upload (when PACS_STORAGE_TYPE=wado-uri)
```bash
PACS_WADO_URI_BASE_URL=http://localhost:8032/dcm4chee-arc/aets/DCM4CHEE/wado
PACS_WADO_URI_AUTH_TOKEN=                         # Optional Bearer token
PACS_WADO_URI_TIMEOUT_MS=120000
PACS_WADO_URI_POOL_SIZE=10
```

### Common Settings
```bash
PACS_TRANSFER_MAX_RETRIES=2
PACS_TRANSFER_RETRY_DELAY_MS=1000
UPLOAD_ZIP_TRANSFER_CONCURRENCY=8           # Concurrent ZIP file transfers
```

## Architecture Overview

### S3 Storage Flow
1. Upload → Virus Scan → Upload to S3 bucket
2. Downloader reads from S3 bucket
3. PACS integration happens downstream (separate process)

### Direct PACS Upload Flow
1. Upload → Virus Scan → STOW-RS direct to PACS
2. Downloader queries PACS directly via QIDO-RS/WADO-RS
3. No intermediate storage layer

## Choosing the Right Storage Type

### Use S3 when:
- You have an existing S3-compatible storage infrastructure
- You need to decouple upload from PACS ingestion
- You want to buffer uploads before PACS processing
- Your PACS doesn't support DICOMweb or has strict rate limits

### Use Direct PACS Upload when:
- You want immediate PACS ingestion
- You have a modern PACS with DICOMweb support
- You want to reduce storage infrastructure complexity
- You need real-time availability in the PACS

## Migration Guide

### From S3 to Direct PACS Upload
1. Ensure your PACS supports STOW-RS
2. Set `PACS_STORAGE_TYPE=wado-rs`
3. Configure `PACS_WADO_RS_BASE_URL` to point to your PACS
4. Remove S3-specific environment variables
5. Test with a small study first

### From Direct PACS Upload to S3
1. Set up S3-compatible storage (MinIO/AWS S3)
2. Set `PACS_STORAGE_TYPE=s3`
3. Configure S3 environment variables
4. Ensure downstream PACS ingestion pipeline exists

## Troubleshooting

### Direct PACS Upload Issues
- Check PACS STOW-RS endpoint accessibility
- Verify authentication tokens if required
- Ensure PACS accepts multipart/related content type
- Check PACS logs for STOW-RS errors

### S3 Storage Issues
- Verify S3 endpoint and credentials
- Check bucket permissions
- Ensure proper path-style setting for MinIO
- Monitor S3 connection timeouts

## Performance Considerations

### Direct PACS Upload
- **Pros**: No intermediate storage, immediate availability
- **Cons**: PACS becomes bottleneck, potential rate limiting

### S3 Storage
- **Pros**: Decouples upload from PACS, can handle burst traffic
- **Cons**: Additional infrastructure, delayed PACS availability

## Monitoring

Monitor these metrics for each storage type:

### S3 Storage
- Upload latency to S3
- S3 error rates
- Storage utilization

### Direct PACS Upload
- STOW-RS response times
- PACS error rates
- PACS connection pool utilization
