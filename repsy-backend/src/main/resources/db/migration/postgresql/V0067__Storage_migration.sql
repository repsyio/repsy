-- RPS-2970 (epic RPS-2948): the migration of an installation to encrypted storage. Each run copies
-- every object of the current storage backend, the trash included on the first run, through the
-- encryption to the backend of STORAGE_MIGRATION_TARGET; the installation serves from its current
-- backend until the switch (STORAGE_BACKEND and a restart). New tables, so nothing to lock.
-- mode: FULL copies every object and the trash (the first run); SYNC copies what is new or changed
-- since "since" and deletes from the target what the source no longer has (every later run).
CREATE TABLE IF NOT EXISTS "storage_migration" (
    "id"           uuid           PRIMARY KEY,
    "target"       varchar(32)    NOT NULL,
    "mode"         varchar(8)     NOT NULL,
    "state"        varchar(16)    NOT NULL,
    "since"        timestamp,
    "started_at"   timestamp      NOT NULL,
    "finished_at"  timestamp
    );

-- One row per repository (scope REPO) and per repository type for its trash (scope TRASH, no
-- repository). last_path is the cursor: the path of the last object handled, in path order, so a run
-- that a restart interrupted goes on after it. repo_name is kept for the report of a repository that
-- is deleted later.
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
