-- RPS-2952 (epic RPS-2948): rekey and crypto-shredding of the repository keys of the storage
-- encryption.
-- shred_after: the deleted repository's key is deleted once its trash window is over (the
-- crypto-shredding); null while the repository exists. repo_storage_key holds one row per
-- repository (two during a rekey), so the column needs no index.
SET lock_timeout = '5s';
ALTER TABLE "repo_storage_key" ADD COLUMN IF NOT EXISTS "shred_after" timestamp;

-- A rekey gives a repository a new key and moves its objects to the names of that key, their
-- content encrypted again. The objects still to move are the ones stored under the names of
-- previous_key_id, so the row holds the state and the count for the key page, not a cursor. A row
-- in RUNNING is resumed at startup.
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
