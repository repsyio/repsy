-- RPS-2951: the master key of the storage encryption. Same statements as the PostgreSQL V0065.
CREATE TABLE IF NOT EXISTS "storage_master_key" (
    "id"                     uuid           PRIMARY KEY,
    "key_id"                 varchar(64)    NOT NULL,
    "check_value"            varchar(255)   NOT NULL,
    "source"                 varchar(16)    NOT NULL,
    "created_at"             timestamp      NOT NULL,
    "recovery_confirmed_at"  timestamp,
    "retired_at"             timestamp,
    CONSTRAINT "uq_storage_master_key__key_id" UNIQUE ("key_id")
    );

ALTER TABLE "repo_storage_key" ADD COLUMN IF NOT EXISTS "master_key_id" varchar(64);
