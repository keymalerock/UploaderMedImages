ALTER TABLE audit_log
    ADD COLUMN IF NOT EXISTS study_uid VARCHAR(64);

ALTER TABLE audit_log
    ALTER COLUMN file_id DROP NOT NULL;

ALTER TABLE audit_log
    DROP CONSTRAINT IF EXISTS chk_audit_log_target;

ALTER TABLE audit_log
    ADD CONSTRAINT chk_audit_log_target
        CHECK (file_id IS NOT NULL OR study_uid IS NOT NULL);

CREATE INDEX IF NOT EXISTS idx_audit_log_study_uid ON audit_log (study_uid);
