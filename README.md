# Uploader Downloader

Reactive medical file transfer platform with PACS integration, supporting upload, virus scanning, and secure download workflows.

## Platform Baseline

| Component | Version |
|-----------|---------|
| **Java** | 21 LTS (Amazon Corretto) |
| **Spring Boot** | 3.4.3 |
| **Spring Cloud** | 2024.0.1 |
| **Spring WebFlux** | Reactive stack |
| **R2DBC** | Reactive PostgreSQL driver |
| **PostgreSQL** | 16+ |
| **MinIO / S3** | S3-compatible object store |
| **ClamAV** | Antivirus via clamd protocol |
| **Resilience4j** | Circuit breakers for PACS and S3 |
| **Angular** | Frontend client |

> Docker images use `amazoncorretto:21.0.6-alpine3.21`.

## System Architecture

```text
                          ┌──────────────────────────────────┐
                          │         Edge Proxy (NGINX)        │
                          │  TLS termination, basic auth gate │
                          └────────────┬─────────────────────┘
                                       │
                          ┌────────────▼─────────────────────┐
                          │     api-gateway  :8080            │
                          │  Spring Cloud Gateway             │
                          │  JWT validation, tenant identity  │
                          │  Rate limiting (Caffeine bucket)  │
                          │  Header sanitation                │
                          └──┬─────────────────────────┬─────┘
                             │                         │
               ┌─────────────▼────────┐   ┌───────────▼──────────────┐
               │ uploader-service     │   │ downloader-service        │
               │ :8081                │   │ :8082                     │
               │ Upload, validate,    │   │ File download (from S3)   │
               │ ClamAV virus scan,   │   │ File status, listing      │
               │ PACS transfer        │   │ PACS study download (ZIP) │
               └──┬──┬───────────────┘   └──┬──┬─────────────────────┘
                  │  │                       │  │
                  ▼  ▼                       ▼  ▼
             PostgreSQL (R2DBC)         PostgreSQL (R2DBC)

  Uploader — PACS Transfer             Downloader — PACS Access
  (one of, via PACS_STORAGE_TYPE):     ┌─ File fetch: S3 (GetObject)
  ├── S3 / MinIO (PutObject)           └─ Study query (one of):
  ├── STOW-RS (DICOMweb)                  ├── DICOMweb: QIDO-RS + WADO-RS
  ├── WADO-URI (STOW-RS)                  └── DIMSE: C-FIND + C-GET
  └── DIMSE (C-STORE)
```

## Module Structure

| Module | Purpose |
|--------|---------|
| `common-security` | JWT validation, identity resolution, log sanitization, IP resolution |
| `common-domain` | Shared domain models, exceptions, R2DBC converters, S3 configuration |
| `api-gateway` | Entry point with rate limiting, tenant isolation, and routing |
| `uploader-service` | File upload, virus scanning, PACS transfer pipeline |
| `downloader-service` | File download, status tracking, PACS ZIP streaming |
| `frontend` | Angular client interface |

```text
uploader-downloader/
├── common-security/
├── common-domain/
├── api-gateway/
├── uploader-service/
├── downloader-service/
├── frontend/
├── docker-compose.yml
└── pom.xml
```

Java services follow hexagonal architecture (ports & adapters):

- **`domain/model`** — entities, enums, value objects
- **`domain/port`** — port interfaces (repositories, storage, PACS, virus scan)
- **`domain/exception`** — sealed exception hierarchy with exhaustive pattern matching
- **`application/usecase`** — use cases and orchestration logic
- **`application/pipeline`** — `ScanPipeline` and `TransferPipeline` stages (uploader)
- **`adapter/in/web`** — REST controllers and DTOs
- **`infrastructure`** — R2DBC persistence, S3, ClamAV, PACS adapters, resilience, config

Key design patterns:
- **Sealed exceptions** — `DomainException` hierarchy with exhaustive `switch` in `GlobalExceptionHandler`. Stack trace suppressed for reactive performance.
- **Reactive end-to-end** — WebFlux + R2DBC + S3AsyncClient, no blocking on event loop.
- **Virtual threads** — For blocking I/O (ClamAV socket, DIMSE associations, file system, ZIP streaming).
- **Circuit breakers** — Resilience4j on both PACS S3 (uploader) and DICOMweb/S3 (downloader).
- **Atomic status transitions** — `claimForProcessing()` uses status-guarded SQL UPDATE to prevent race conditions in multi-instance deployments.
- **Orphan file cleanup** — Scheduled task deletes local files with no matching database record after a configurable grace period.

## Security Architecture

### Layered Security Model

1. **Edge proxy** — terminates TLS, routes traffic, rejects unauthenticated requests
2. **`api-gateway`** — validates JWTs, derives tenant/user identity from claims, strips spoofable headers, rate limiting
3. **Internal services** — validate JWTs independently, enforce tenant scoping and business authorization

### Identity Contract

Required JWT claims:
- `iss` and `aud` — issuer and audience
- One configured tenant claim (`AUTH_TENANT_CLAIM`, default: `tenant_id`)
- One usable identity claim from `AUTH_USER_CLAIMS` (default: `preferred_username,email,client_id,azp,sub`)

When auth is enabled, `api-gateway` strips incoming `Tenant-Id` and `X-User-ID` headers and re-derives them from validated JWT claims.

When auth is disabled (`dev` profile only), legacy headers are accepted for local testing.

### Rate Limiting

Gateway uses an **in-memory Caffeine token-bucket** rate limiter per tenant (default: 50 req/s, burst 100). Lock-free CAS implementation. For multi-instance production, use distributed rate limiting (Redis) or edge proxy.

### Security Headers

The gateway adds `X-Content-Type-Options: nosniff`, `X-Frame-Options: DENY`, `X-XSS-Protection: 0`, `Referrer-Policy: strict-origin-when-cross-origin`, `Cache-Control: no-store`, and `Strict-Transport-Security` (prod profile) via default filters.

## File Processing Pipeline

```text
                          ┌─── HTTP Response (202 Accepted) ───► Client
                          │
Upload ─► Validate ─► Stage* ─► Persist Metadata ─► Audit ─► Async Queue
                                                                  │
                                                                  ▼
                                                        Claim (atomic)
                                                                  │
                                                                  ▼
                                                     ClamAV Virus Scan
                                                                  │
                                                    ┌─────────────┼─────────────┐
                                                    ▼             ▼             ▼
                                                  CLEAN        SKIPPED      INFECTED
                                                    │             │             │
                                                    ▼             ▼             ▼
                                              PACS Transfer  PACS Transfer   ABORT
                                              ┌─────┼─────┬──────┐
                                              ▼     ▼     ▼      ▼
                                             S3  STOW-RS  WADO  DIMSE
                                                                  │
                                                                  ▼
                                                     Delete staged file*
```

\* **Staged file**: the upload is temporarily written to local disk for async processing (virus scan reads from disk, PACS adapters read from disk). After successful transfer, the staged file is deleted (`delete-local-after-transfer: true`). This is not permanent storage.

### Processing States

| Status | Description |
|--------|-------------|
| `UPLOADED` | File received and staged for processing |
| `SCANNING` | ClamAV virus scan in progress |
| `SCAN_PASSED` | Scan complete — file is clean or scan skipped |
| `SCAN_FAILED` | File is infected or scan errored — transfer aborted |
| `TRANSFERRING` | PACS transfer in progress |
| `TRANSFERRED` | Successfully stored in PACS, staged file deleted |
| `TRANSFER_FAILED` | PACS transfer failed after retries |

### PACS Storage Backends

Configured via `PACS_STORAGE_TYPE`:

| Value | Protocol | Use Case |
|-------|----------|----------|
| `s3` (default) | S3 `PutObject` | AWS S3, MinIO, any S3-compatible storage |
| `wado-rs` | STOW-RS (DICOMweb) | Direct upload to PACS via RESTful DICOM |
| `wado-uri` | STOW-RS via WADO-URI | PACS with WADO-URI base URL |
| `dimse` | C-STORE (DICOM native) | Traditional DICOM PACS via DIMSE protocol |

### Recovery

Scheduled task runs every 15 seconds to recover files stuck in intermediate states. Only processes files with `updated_at` older than 2 minutes. Uses atomic `claimForProcessing()` to prevent duplicate processing across instances.

## API Endpoints

All endpoints are accessed through `api-gateway`. If `GATEWAY_BASE_PATH` is set (e.g., `/uploader-downloader`), all paths are prefixed accordingly.

| Method | Path | Description |
|--------|------|-------------|
| `POST` | `/api/v1/files/upload` | Upload single file |
| `POST` | `/api/v1/files/upload/batch` | Upload multiple files |
| `GET` | `/api/v1/files?page=0&size=50` | List files (paginated, max 200) |
| `GET` | `/api/v1/files/status/{fileId}` | Get file status |
| `GET` | `/api/v1/files/status/{fileId}/audit` | Get audit trail |
| `GET` | `/api/v1/files/download/{fileId}` | Download file from PACS |
| `GET` | `/api/v1/pacs/studies/{studyUid}/download` | Download DICOM study as ZIP |

## Configuration

### Key Environment Variables

| Variable | Purpose | Default |
|----------|---------|---------|
| `AUTH_ENABLED` | Enable JWT validation | `true` |
| `JWT_ISSUER_URI` | OIDC issuer URI | Required in prod |
| `AUTH_TENANT_CLAIM` | JWT tenant claim path | `tenant_id` |
| `AUTH_USER_CLAIMS` | Ordered user identity claims | `preferred_username,email,client_id,azp,sub` |
| `GATEWAY_BASE_PATH` | URL prefix for all routes | `` (empty) |
| `DB_HOST`, `DB_PORT`, `DB_NAME`, `DB_USERNAME`, `DB_PASSWORD` | PostgreSQL | localhost:5432/uploader_db |
| `STORAGE_BASE_PATH` | Local storage root | `/var/uploader-downloader/uploads` |
| `PACS_STORAGE_TYPE` | Storage backend | `s3` |
| `PACS_S3_ENDPOINT`, `PACS_S3_REGION`, `PACS_S3_ACCESS_KEY`, `PACS_S3_SECRET_KEY`, `PACS_S3_BUCKET` | S3/MinIO | Required |
| `PACS_S3_PATH_STYLE` | Force path-style S3 | `false` (prod), `true` (dev/MinIO) |
| `AV_ENABLED` | Enable ClamAV scanning | `false` (dev), `true` (prod) |
| `CLAMAV_HOST`, `CLAMAV_PORT` | ClamAV daemon | localhost:3310 |
| `RATE_LIMIT_RPS` | Requests per second per tenant | `50` |
| `RATE_LIMIT_BURST` | Token bucket burst capacity | `100` |
| `PACS_CIRCUIT_BREAKER_ENABLED` | Enable circuit breakers on downloader | `false` (dev), `true` (prod) |
| `UPLOAD_ZIP_TRANSFER_CONCURRENCY` | Concurrent ZIP file transfers | `8` |

### Profiles

- **`dev`** — Auth disabled, Flyway `baseline-on-migrate: true`, debug logging, local MinIO defaults
- **`prod`** — Auth required, env vars for all secrets, Prometheus metrics, B3 tracing, circuit breakers enabled

## Local Development

### Infrastructure

```bash
docker compose up -d postgres minio minio-init clamav
```

- PostgreSQL: `localhost:5433`
- MinIO API: `localhost:9000` / Console: `localhost:9001`
- ClamAV: `localhost:3310`

### Build & Run

```bash
mvn clean verify

mvn -pl uploader-service spring-boot:run "-Dspring-boot.run.profiles=dev"
mvn -pl downloader-service spring-boot:run "-Dspring-boot.run.profiles=dev"
mvn -pl api-gateway spring-boot:run "-Dspring-boot.run.profiles=dev"

cd frontend && npm install && npm start
```

## Docker

All services use `amazoncorretto:21.0.6-alpine3.21` with production-tuned JVM flags:

```
-XX:+UseZGC
-XX:MaxRAMPercentage=75.0
-XX:+UseStringDeduplication          # uploader/downloader only
-XX:+ExitOnOutOfMemoryError
-Djava.security.egd=file:/dev/./urandom
-Dnetworkaddress.cache.ttl=30
```

Health checks use Spring Boot Actuator with a 90-second start period. Non-root user (`appuser`) in all containers.

Resource limits in docker-compose: gateway 1 GB, services 2 GB each.

## Database

- **Driver**: R2DBC (reactive) for queries, JDBC for Flyway migrations
- **Schema migrations**: Managed by `uploader-service` via Flyway; `downloader-service` has Flyway disabled (shared database)
- **Audit compliance**: `audit_log.file_id` FK uses `ON DELETE SET NULL` — audit logs survive file deletion (HIPAA)
- **Enum handling**: R2DBC custom converters with error logging for invalid database values

### Key Indexes

- `idx_file_metadata_tenant` — tenant-scoped queries
- `idx_file_metadata_tenant_status` — status filtering per tenant
- `idx_file_metadata_uploaded_at` — ordering by upload time
- `idx_audit_log_file_id`, `idx_audit_log_tenant`, `idx_audit_log_study_uid` — audit trail lookups

## Production Checklist

### Networking
- Expose only the edge proxy externally
- Keep `uploader-service`, `downloader-service`, PostgreSQL, MinIO, and ClamAV on private networks

### Security
- Enable auth in gateway and both internal services
- Use a real OIDC issuer with managed secrets (AWS Secrets Manager, Vault, or K8s secrets)
- Pin container images — never use `latest` for MinIO/ClamAV in production
- Replace all default credentials from compose manifests

### Observability
- **Prometheus** endpoint via `micrometer-registry-prometheus` in prod profile
- **Structured JSON logging** via Logstash encoder with `traceId`, `spanId`, `tenantId`, `userId` in MDC
- **Distributed tracing** via Micrometer Tracing (Brave bridge) with B3 propagation
- Sampling: `TRACING_SAMPLING_PROBABILITY` (default: 10%)

### Storage & Data
- Enable orphan cleanup (`CLEANUP_ORPHAN_ENABLED=true`) and tune grace period
- Configure `delete-local-after-transfer=true` to free staging disk space
- Set up PostgreSQL backups; ensure R2DBC pool `max-size` < PostgreSQL `max_connections`

### ClamAV
- **Must be enabled in production** (`AV_ENABLED=true`) for medical compliance
- Keep virus definitions updated (clamd auto-updates via freshclam)

### Kubernetes (if applicable)
- `livenessProbe` and `readinessProbe` against `/actuator/health/liveness` and `/actuator/health/readiness`
- Resource `requests` and `limits` for memory
- PVC for `STORAGE_BASE_PATH` in the uploader-service

## Scalability Considerations

### Current Architecture (Single-Node)
- **Rate limiting**: In-memory Caffeine token bucket per gateway instance
- **File processing**: Local reactive queue per uploader instance
- **Circuit breakers**: Per-instance Resilience4j state

### Multi-Instance Scaling with Redis
1. **Rate limiting** → Redis-backed token bucket
2. **File processing queue** → Redis Streams for distributed coordination
3. **Circuit breaker state** → Shared via Redis or sidecar