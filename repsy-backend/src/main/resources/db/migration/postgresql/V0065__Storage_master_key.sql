-- RPS-2951 (epic RPS-2948): the master key of the storage encryption, never the key itself. key_id
-- names the key; check_value is a random value wrapped by it, which only the right key unwraps, so
-- a wrong STORAGE_ENCRYPT_KEY is refused at startup. source is ENVIRONMENT (STORAGE_ENCRYPT_KEY or
-- a key file) or PANEL (generated at the first setup); a PANEL key is not used until an ADMIN
-- confirms the recovery file (recovery_confirmed_at). retired_at is set by a rotation (RPS-2952).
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

-- The master key that wraps each data key, for the diagnostics (repositories per key id) and for
-- the rewrap of a rotation (RPS-2952). Null on the keys of RPS-2950, which the startup check fills
-- in once it has unwrapped one of them with the configured key.
SET lock_timeout = '5s';
ALTER TABLE "repo_storage_key" ADD COLUMN IF NOT EXISTS "master_key_id" varchar(64);
