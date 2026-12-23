-- RPS-2952: rekey and crypto-shredding. Same statements as the PostgreSQL V0066.
ALTER TABLE "repo_storage_key" ADD COLUMN IF NOT EXISTS "shred_after" timestamp;

CREATE TABLE IF NOT EXISTS "repo_storage_rekey" (
    "id"               uuid           PRIMARY KEY,
    "repo_id"          uuid           NOT NULL,
    "previous_key_id"  uuid           NOT NULL,
    "new_key_id"       uuid           NOT NULL,
    "state"            varchar(16)    NOT NULL,
    "moved_objects"    bigint         NOT NULL,
    "started_at"       timestamp      NOT NULL,
    "finished_at"      timestamp
    );

CREATE INDEX IF NOT EXISTS "idx_repo_storage_rekey__repo_id" ON "repo_storage_rekey" ("repo_id");
