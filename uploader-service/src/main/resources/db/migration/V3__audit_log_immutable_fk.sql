-- Remove ON DELETE CASCADE from audit_log.file_id FK.
-- Audit logs must be immutable and independent of file lifecycle (HIPAA compliance).
ALTER TABLE audit_log DROP CONSTRAINT IF EXISTS audit_log_file_id_fkey;

ALTER TABLE audit_log
    ADD CONSTRAINT audit_log_file_id_fkey
        FOREIGN KEY (file_id) REFERENCES file_metadata(id) ON DELETE SET NULL;
