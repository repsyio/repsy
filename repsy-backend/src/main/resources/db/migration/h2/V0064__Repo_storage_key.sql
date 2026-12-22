-- RPS-2950: the data keys of the storage encryption. Same statements as the PostgreSQL V0064.
CREATE TABLE IF NOT EXISTS "repo_storage_key" (
    "id"           uuid           PRIMARY KEY,
    "repo_id"      uuid           NOT NULL,
    "wrapped_key"  varchar(255)   NOT NULL,
    "created_at"   timestamp      NOT NULL
    );

CREATE INDEX IF NOT EXISTS "idx_repo_storage_key__repo_id" ON "repo_storage_key" ("repo_id");
