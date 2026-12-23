-- RPS-2970: the migration to encrypted storage. Same statements as the PostgreSQL V0067.
CREATE TABLE IF NOT EXISTS "storage_migration" (
    "id"           uuid           PRIMARY KEY,
    "target"       varchar(32)    NOT NULL,
    "mode"         varchar(8)     NOT NULL,
    "state"        varchar(16)    NOT NULL,
    "since"        timestamp,
    "started_at"   timestamp      NOT NULL,
    "finished_at"  timestamp
    );

CREATE TABLE IF NOT EXISTS "storage_migration_progress" (
    "id"                 uuid           PRIMARY KEY,
    "migration_id"       uuid           NOT NULL,
    "scope"              varchar(8)     NOT NULL,
    "repo_type"          varchar(16)    NOT NULL,
    "repo_id"            uuid,
    "repo_name"          varchar(25),
    "state"              varchar(16)    NOT NULL,
    "last_path"          text,
    "copied_objects"     bigint         NOT NULL,
    "copied_bytes"       bigint         NOT NULL,
    "unchanged_objects"  bigint         NOT NULL,
    "deleted_objects"    bigint         NOT NULL,
    "skipped_objects"    bigint         NOT NULL,
    "failed_objects"     bigint         NOT NULL,
    "error"              varchar(512),
    "started_at"         timestamp,
    "finished_at"        timestamp,
    CONSTRAINT "fk_storage_migration_progress__migration" FOREIGN KEY ("migration_id")
        REFERENCES "storage_migration" ("id") ON DELETE CASCADE
    );

CREATE INDEX IF NOT EXISTS "idx_storage_migration_progress__migration_id"
    ON "storage_migration_progress" ("migration_id");
