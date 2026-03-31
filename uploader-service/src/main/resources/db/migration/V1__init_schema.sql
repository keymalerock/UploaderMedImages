-- Uploader Downloader - Initial Schema
-- Supports multi-tenancy, full audit trail, and file lifecycle tracking

CREATE EXTENSION IF NOT EXISTS "uuid-ossp";

-- File metadata table: stores all metadata about uploaded files
CREATE TABLE file_metadata (
    id              UUID PRIMARY KEY DEFAULT uuid_generate_v4(),
    tenant_id       VARCHAR(64)     NOT NULL,
    original_filename VARCHAR(512)  NOT NULL,
    stored_filename VARCHAR(512)    NOT NULL,
    content_type    VARCHAR(128),
    file_size       BIGINT,
    sha256_hash     VARCHAR(64),
    local_path      VARCHAR(1024)   NOT NULL,
    processing_status VARCHAR(32)   NOT NULL DEFAULT 'UPLOADED',
    scan_status     VARCHAR(32)     NOT NULL DEFAULT 'PENDING',
    transfer_status VARCHAR(32)     NOT NULL DEFAULT 'PENDING',
    pacs_object_key VARCHAR(1024),
    retry_count     INTEGER         NOT NULL DEFAULT 0,
    error_message   TEXT,
    uploaded_by     VARCHAR(256),
    uploaded_at     TIMESTAMPTZ     NOT NULL DEFAULT NOW(),
    updated_at      TIMESTAMPTZ     NOT NULL DEFAULT NOW()
);

-- Indexes for efficient tenant-scoped queries and status filtering
CREATE INDEX idx_file_metadata_tenant ON file_metadata (tenant_id);
CREATE INDEX idx_file_metadata_tenant_status ON file_metadata (tenant_id, processing_status);
CREATE INDEX idx_file_metadata_uploaded_at ON file_metadata (uploaded_at DESC);

-- Audit log table: records every action performed on a file for compliance
CREATE TABLE audit_log (
    id              UUID PRIMARY KEY DEFAULT uuid_generate_v4(),
    file_id         UUID            NOT NULL REFERENCES file_metadata(id) ON DELETE CASCADE,
    tenant_id       VARCHAR(64)     NOT NULL,
    action          VARCHAR(64)     NOT NULL,
    details         TEXT,
    performed_by    VARCHAR(256),
    created_at      TIMESTAMPTZ     NOT NULL DEFAULT NOW()
);

-- Indexes for audit trail queries
CREATE INDEX idx_audit_log_file_id ON audit_log (file_id);
CREATE INDEX idx_audit_log_tenant ON audit_log (tenant_id);
CREATE INDEX idx_audit_log_created_at ON audit_log (created_at DESC);

-- Constraint: enforce valid processing status values
ALTER TABLE file_metadata ADD CONSTRAINT chk_processing_status
    CHECK (processing_status IN ('UPLOADED', 'SCANNING', 'SCAN_PASSED', 'SCAN_FAILED', 'TRANSFERRING', 'TRANSFERRED', 'TRANSFER_FAILED'));

-- Constraint: enforce valid scan status values
ALTER TABLE file_metadata ADD CONSTRAINT chk_scan_status
    CHECK (scan_status IN ('PENDING', 'CLEAN', 'INFECTED', 'SKIPPED', 'ERROR'));

-- Constraint: enforce valid transfer status values
ALTER TABLE file_metadata ADD CONSTRAINT chk_transfer_status
    CHECK (transfer_status IN ('PENDING', 'IN_PROGRESS', 'COMPLETED', 'FAILED'));
